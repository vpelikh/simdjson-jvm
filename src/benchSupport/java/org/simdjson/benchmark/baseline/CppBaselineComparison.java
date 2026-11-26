package org.simdjson.benchmark.baseline;

import org.simdjson.benchmark.perfdiff.RegressionReport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compares the Java port's JMH parse throughput against a C++ simdjson baseline on the same
 * machine, i.e. the C++ reference implementation.
 *
 * <p>The companion shell script {@code src/jmh/cpp-baseline/run-baseline.sh} builds and runs a small
 * C++ DOM-parse driver against the corpus, emitting lines of the form
 * {@code <file> iters=N checksum=C <gigabytes-per-second> GB/s}. This class reads that output plus a
 * JMH {@code results.json}, converts the JMH {@code ParseBenchmark.parse} ops/s into GB/s using the
 * file sizes, and prints a side-by-side table with the Java/C++ ratio.
 *
 * <p>This is the port's analogue of the {@code perfdiff} cross-implementation comparison, but
 * across languages rather than across revisions. It is deliberately a plain tool (no JMH
 * annotations) so it can be run from the benchmark jar or a Gradle task.
 */
public final class CppBaselineComparison {

    private CppBaselineComparison() {
        // utility class
    }

    /** One C++ baseline measurement. */
    public record Baseline(String file, long iterations, long checksum, double gigabytesPerSecond) {
    }

    /**
     * Parse the C++ driver's output.
     *
     * <p>Expected format, one measurement per line:
     * {@code <file> iters=<n> checksum=<c> <gbs> GB/s}
     */
    public static Map<String, Baseline> parseBaseline(String output) {
        Map<String, Baseline> baselines = new LinkedHashMap<>();
        for (String line : output.split("\\R")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 5 || !line.contains("GB/s")) {
                continue;
            }
            try {
                String file = Path.of(parts[0]).getFileName().toString();
                long iterations = Long.parseLong(parts[1].substring("iters=".length()));
                long checksum = Long.parseLong(parts[2].substring("checksum=".length()));
                double gbs = Double.parseDouble(parts[3]);
                baselines.put(file, new Baseline(file, iterations, checksum, gbs));
            } catch (RuntimeException e) {
                // Skip malformed lines (e.g. the "load failed" diagnostic).
            }
        }
        return baselines;
    }

    /**
     * Convert the JMH {@code ParseBenchmark.parse(file=...)} ops/s into GB/s.
     *
     * @param jmhThroughput the parsed JMH throughputs
     * @param fileSizes the size in bytes of each corpus file
     * @return GB/s keyed by file name
     */
    public static Map<String, Double> javaGigabytesPerSecond(Map<String, Double> jmhThroughput,
                                                             Map<String, Long> fileSizes) {
        Map<String, Double> out = new LinkedHashMap<>();
        jmhThroughput.forEach((key, opsPerSecond) -> {
            if (!key.contains(".ParseBenchmark.parse(")) {
                return;
            }
            String file = paramValue(key, "file");
            Long size = fileSizes.get(file);
            if (file != null && size != null) {
                out.put(file, opsPerSecond * size / 1e9);
            }
        });
        return out;
    }

    /** Extract one parameter value from a JMH key of the form {@code bench(a=b, c=d)}. */
    public static String paramValue(String key, String param) {
        int open = key.indexOf('(');
        int close = key.lastIndexOf(')');
        if (open < 0 || close < open) {
            return null;
        }
        for (String pair : key.substring(open + 1, close).split(",")) {
            String[] kv = pair.trim().split("=", 2);
            if (kv.length == 2 && kv[0].equals(param)) {
                return kv[1];
            }
        }
        return null;
    }

    /** Render the side-by-side comparison table. */
    public static String report(Map<String, Baseline> baselines, Map<String, Double> javaGbs,
                               Map<String, Long> fileSizes) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-24s %10s %10s %10s %8s%n",
                "file", "size", "C++ GB/s", "Java GB/s", "Java/C++"));
        sb.append("-".repeat(68)).append(System.lineSeparator());
        List<String> files = new ArrayList<>(baselines.keySet());
        for (String file : files) {
            Baseline baseline = baselines.get(file);
            Double javaValue = javaGbs.get(file);
            Long size = fileSizes.get(file);
            if (javaValue == null) {
                sb.append(String.format("%-24s %10d %10.3f %10s %8s%n",
                        file, size != null ? size : 0, baseline.gigabytesPerSecond(), "n/a", "n/a"));
                continue;
            }
            double ratio = baseline.gigabytesPerSecond() == 0 ? Double.NaN
                    : javaValue / baseline.gigabytesPerSecond();
            sb.append(String.format("%-24s %10d %10.3f %10.3f %8.2fx%n",
                    file, size != null ? size : 0,
                    baseline.gigabytesPerSecond(), javaValue, ratio));
        }
        return sb.toString();
    }

    /**
     * Command-line entry point.
     *
     * <pre>
     *   CppBaselineComparison &lt;cpp-baseline-output.txt&gt; &lt;jmh-results.json&gt; [&lt;data-dir&gt;]
     * </pre>
     */
    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println(
                    "Usage: CppBaselineComparison <cpp-baseline-output.txt> <jmh-results.json> [<data-dir>]");
            System.exit(2);
            return;
        }
        Path baselineOutput = Path.of(args[0]);
        Path jmhResults = Path.of(args[1]);
        Path dataDir = args.length >= 3 ? Path.of(args[2]) : Path.of("build", "benchmark-data");

        Map<String, Baseline> baselines =
                parseBaseline(Files.readString(baselineOutput, StandardCharsets.UTF_8));
        if (baselines.isEmpty()) {
            System.err.println("no baseline measurements parsed from " + baselineOutput);
            System.exit(2);
            return;
        }
        Map<String, Long> sizes = new LinkedHashMap<>();
        for (String file : baselines.keySet()) {
            Path path = dataDir.resolve(file);
            if (Files.isRegularFile(path)) {
                sizes.put(file, Files.size(path));
            }
        }
        if (!Files.isRegularFile(jmhResults)) {
            System.err.println("missing JMH results: " + jmhResults);
            System.err.println("run a JMH JSON benchmark first, e.g.:");
            System.err.println("  ./gradlew jmh -Pjmh.include='.*ParseBenchmark.parse$' -Pjmh.resultFormat=JSON");
            System.err.println("then re-run: ./gradlew compareToCpp");
            System.exit(2);
            return;
        }
        Map<String, Double> jmhThroughput = RegressionReport.readThroughputs(jmhResults);
        Map<String, Double> javaGbs = javaGigabytesPerSecond(jmhThroughput, sizes);
        System.out.print(report(baselines, javaGbs, sizes));
    }
}