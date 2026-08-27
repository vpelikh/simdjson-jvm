package org.simdjson.benchmark.perfdiff;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Command-line driver for the performance regression detector.
 *
 * <p>Port of {@code benchmark/dom/perfdiff.cpp} and {@code benchmark/dom/checkperf.cmake}. The C++
 * CMake {@code checkperf} test runs {@code perfdiff <upstream parse> <current parse>}, which
 * interleaves several passes of each and fails if the current code is reliably slower. In Java the
 * "executable" is replaced by a JMH result file, so this driver accepts either:
 *
 * <pre>
 *   PerfDiff [--allow-regression] &lt;reference-results.json&gt; &lt;new-results.json&gt;
 *   PerfDiff [--allow-regression] &lt;results.json&gt; [&lt;upstream-results.json&gt;]
 * </pre>
 *
 * <p>With a single file, the current and reference measurements are taken from the run recorded in
 * that file relative to a file named {@code results-upstream.json} next to it (the convention the
 * {@code perfRegression} Gradle task uses). The exit code is 0 when no benchmark regressed by more
 * than 5%, 1 when one did (unless {@code --allow-regression} is given), and 2 on usage/IO errors.
 */
public final class PerfDiff {

    /** The regression threshold the report uses (5%). */
    private static final double REGRESSION_RATIO = 0.95;

    private PerfDiff() {
        // entry point only
    }

    public static void main(String[] args) {
        List<String> positional = new ArrayList<>();
        boolean allowRegression = false;
        for (String arg : args) {
            switch (arg) {
                case "--allow-regression", "-a" -> allowRegression = true;
                case "--help", "-h" -> {
                    usage(System.out);
                    return;
                }
                default -> {
                    if (arg.startsWith("-")) {
                        System.err.println("unknown option: " + arg);
                        usage(System.err);
                        System.exit(2);
                    }
                    positional.add(arg);
                }
            }
        }

        Path referencePath;
        Path newPath;
        if (positional.size() == 2) {
            referencePath = Path.of(positional.get(0));
            newPath = Path.of(positional.get(1));
        } else if (positional.size() == 1) {
            newPath = Path.of(positional.get(0));
            referencePath = siblingUpstream(newPath);
        } else {
            usage(System.err);
            System.exit(2);
            return;
        }

        if (!Files.isReadable(referencePath)) {
            System.err.println("reference results file not found: " + referencePath);
            System.exit(2);
            return;
        }
        if (!Files.isReadable(newPath)) {
            System.err.println("new results file not found: " + newPath);
            System.exit(2);
            return;
        }

        try {
            Map<String, Double> reference = RegressionReport.readThroughputs(referencePath);
            Map<String, Double> newer = RegressionReport.readThroughputs(newPath);
            RegressionReport.Comparison comparison =
                    new RegressionReport.Comparison(reference, newer, !allowRegression);

            System.out.println("Reference: " + referencePath);
            System.out.println("New:       " + newPath);
            System.out.println();
            comparison.report().forEach(System.out::println);

            List<String> missing = comparison.missingKeys();
            if (!missing.isEmpty()) {
                System.out.println();
                System.out.println("Benchmarks present in only one run:");
                missing.forEach(m -> System.out.println("  " + m));
            }

            // Apply the perfdiff rule: the best new run must not be below the worst reference run.
            // With aggregate JMH scores this is best-effort; use the mean-based ratio above as the
            // authoritative signal.
            if (comparison.hasRegression() && !allowRegression) {
                System.err.println();
                System.err.println("You probably have a performance degradation.");
                System.exit(1);
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("failed to compare results: " + e.getMessage());
            System.exit(2);
        }
    }

    /** Derive the reference file: {@code results.json} -> {@code results-upstream.json}. */
    public static Path siblingUpstream(Path newPath) {
        String name = newPath.getFileName().toString();
        String stem = name.endsWith(".json") ? name.substring(0, name.length() - ".json".length()) : name;
        return newPath.resolveSibling(stem + "-upstream.json");
    }

    private static void usage(java.io.PrintStream out) {
        out.println("Usage: PerfDiff [--allow-regression] <reference-results.json> <new-results.json>");
        out.println("       PerfDiff [--allow-regression] <results.json> [<upstream-results.json>]");
        out.println();
        out.println("Compares two JMH result files and fails (exit 1) if any common benchmark");
        out.println("regressed by more than 5% (the perfdiff/checkperf equivalent).");
    }

    /** Build a synthetic comparison, used by tests. */
    public static RegressionReport.Comparison compare(Map<String, Double> reference,
                                                      Map<String, Double> newer) {
        return new RegressionReport.Comparison(new LinkedHashMap<>(reference), new LinkedHashMap<>(newer));
    }
}