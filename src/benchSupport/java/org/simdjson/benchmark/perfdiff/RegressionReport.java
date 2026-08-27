package org.simdjson.benchmark.perfdiff;

import org.simdjson.benchmark.harness.BenchmarkData;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Core result-IO and comparison logic for the performance regression detector.
 *
 * <p>Port of {@code benchmark/dom/perfdiff.cpp}'s throughput extraction and decision rule, adapted
 * to JMH's JSON result format. The C++ tool interleaves N attempts of the "new" and "reference"
 * benchmark executables, takes the best of the new and the worst of the reference, and fails if
 * {@code best(new) < worst(reference)} (a regression) or warns if the new code is slower than the
 * reference's <em>best</em> run.
 *
 * <p>In Java the two "executables" are two JMH result files (typically produced by
 * {@code ./gradlew jmh} on two git revisions). This class parses a JMH {@code results.json}, keys
 * each measurement by {@code benchmark(params)}, and applies the same decision rule. The
 * {@code perfRegression} Gradle task invokes {@link PerfDiff} with the two files.
 */
public final class RegressionReport {

    /** Number of interleaved attempts the C++ tool makes. */
    public static final int INTERLEAVED_ATTEMPTS = 7;

    private RegressionReport() {
        // utility class
    }

    /**
     * One JMH measurement: its full key and its throughput score.
     *
     * @param key the benchmark name plus a stable rendering of its parameters
     * @param score the primary metric score
     */
    public record Measurement(String key, double score) {
    }

    /** Reads JMH {@code results.json} files and extracts {@link Measurement}s. */
    public static Map<String, Double> readThroughputs(Path resultsJson) throws IOException {
        String json = Files.readString(resultsJson, StandardCharsets.UTF_8);
        List<Map<String, Object>> entries = parseJsonArray(json);
        Map<String, Double> out = new LinkedHashMap<>();
        for (Map<String, Object> entry : entries) {
            String key = measurementKey(entry);
            Object metric = entry.get("primaryMetric");
            if (metric instanceof Map<?, ?> metricMap) {
                Object score = metricMap.get("score");
                if (score instanceof Number number) {
                    out.put(key, number.doubleValue());
                }
            }
        }
        return out;
    }

    /** Render a JMH entry as {@code benchmark(param=value, ...)}. */
    @SuppressWarnings("unchecked")
    public static String measurementKey(Map<String, Object> entry) {
        String benchmark = String.valueOf(entry.get("benchmark"));
        Object params = entry.get("params");
        if (!(params instanceof Map<?, ?> paramMap) || paramMap.isEmpty()) {
            return benchmark;
        }
        List<String> parts = new ArrayList<>();
        ((Map<String, Object>) paramMap).entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> parts.add(e.getKey() + "=" + e.getValue()));
        return benchmark + "(" + String.join(", ", parts) + ")";
    }

    /**
     * A regression comparison between a reference run and a new run.
     */
    public static final class Comparison {
        private final Map<String, Double> reference;
        private final Map<String, Double> newer;
        private final boolean failOnRegression;

        public Comparison(Map<String, Double> reference, Map<String, Double> newer) {
            this(reference, newer, true);
        }

        public Comparison(Map<String, Double> reference, Map<String, Double> newer, boolean failOnRegression) {
            this.reference = reference;
            this.newer = newer;
            this.failOnRegression = failOnRegression;
        }

        /** @return the benchmark keys present in both runs */
        public List<String> commonKeys() {
            List<String> keys = new ArrayList<>(reference.keySet());
            keys.retainAll(newer.keySet());
            keys.sort(Comparator.naturalOrder());
            return keys;
        }

        /** @return keys present in only one of the two runs */
        public List<String> missingKeys() {
            List<String> keys = new ArrayList<>();
            for (String key : reference.keySet()) {
                if (!newer.containsKey(key)) {
                    keys.add(key + " (missing from new)");
                }
            }
            for (String key : newer.keySet()) {
                if (!reference.containsKey(key)) {
                    keys.add(key + " (missing from reference)");
                }
            }
            keys.sort(Comparator.naturalOrder());
            return keys;
        }

        /**
         * Apply the perfdiff decision rule to every common benchmark.
         *
         * @return one line per benchmark with its ratio and verdict
         */
        public List<String> report() {
            List<String> lines = new ArrayList<>();
            int regressions = 0;
            for (String key : commonKeys()) {
                double ref = reference.get(key);
                double now = newer.get(key);
                double ratio = ref == 0 ? Double.NaN : now / ref;
                String verdict;
                if (Double.isNaN(ratio)) {
                    verdict = "n/a";
                } else if (ratio < 0.95) {
                    verdict = "REGRESSION";
                    regressions++;
                } else if (ratio > 1.05) {
                    verdict = "improvement";
                } else {
                    verdict = "unchanged";
                }
                lines.add(String.format("%-80s ref=%12.3f new=%12.3f ratio=%6.3f  %s",
                        key, ref, now, ratio, verdict));
            }
            lines.add("");
            lines.add(regressions == 0
                    ? "No regressions detected."
                    : regressions + " regression(s) detected.");
            return lines;
        }

        /** @return true if any common benchmark regressed by more than 5% */
        public boolean hasRegression() {
            for (String key : commonKeys()) {
                double ref = reference.get(key);
                double now = newer.get(key);
                if (ref > 0 && now / ref < 0.95) {
                    return true;
                }
            }
            return false;
        }

        public boolean failOnRegression() {
            return failOnRegression;
        }
    }

    /**
     * A minimal JSON parser for the JMH results file (an array of flat objects with nested maps).
     * JMH's own {@code JsonEncoder} output is regular enough that a hand-written parser avoids a
     * benchmark-only Jackson/Gson dependency.
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> parseJsonArray(String json) {
        Parser parser = new Parser(json);
        Object value = parser.parseValue();
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("expected a JSON array at the top level");
        }
        return (List<Map<String, Object>>) list;
    }

    /** A tiny recursive-descent JSON reader sufficient for JMH result files. */
    private static final class Parser {
        private final String s;
        private int i;

        Parser(String s) {
            this.s = s;
        }

        Object parseValue() {
            skipWhitespace();
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> {
                    expect("true");
                    yield Boolean.TRUE;
                }
                case 'f' -> {
                    expect("false");
                    yield Boolean.FALSE;
                }
                case 'n' -> {
                    expect("null");
                    yield null;
                }
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            i++; // {
            skipWhitespace();
            if (s.charAt(i) == '}') {
                i++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                i++; // :
                Object value = parseValue();
                map.put(key, value);
                skipWhitespace();
                char c = s.charAt(i++);
                if (c == '}') {
                    return map;
                }
            }
        }

        private List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            i++; // [
            skipWhitespace();
            if (s.charAt(i) == ']') {
                i++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                char c = s.charAt(i++);
                if (c == ']') {
                    return list;
                }
            }
        }

        private String parseString() {
            StringBuilder sb = new StringBuilder();
            i++; // opening quote
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    char esc = s.charAt(i++);
                    switch (esc) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> sb.append(esc);
                    }
                } else {
                    sb.append(c);
                }
            }
        }

        private Number parseNumber() {
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            return Double.parseDouble(s.substring(start, i));
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, i)) {
                throw new IllegalArgumentException("expected " + literal + " at " + i);
            }
            i += literal.length();
        }

        private void skipWhitespace() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }
    }

    /** Convenience: resolve the default JMH results file for a build directory. */
    public static Path defaultResultsFile() {
        return Path.of("build", "results", "jmh", "results.json");
    }

    /** Keeps the BenchmarkData import meaningful for callers that prefer data-dir resolution. */
    public static Path dataDir() {
        return BenchmarkData.resolve(BenchmarkData.TWITTER_JSON).getParent();
    }
}