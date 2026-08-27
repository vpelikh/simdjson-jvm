package org.simdjson.benchmark;

import org.junit.jupiter.api.Test;
import org.simdjson.benchmark.perfdiff.PerfDiff;
import org.simdjson.benchmark.perfdiff.RegressionReport;
import org.simdjson.benchmark.perfdiff.RegressionReport.Comparison;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the port of {@code benchmark/dom/perfdiff.cpp} and {@code checkperf.cmake}: JMH result
 * parsing and the regression decision rule.
 */
class PerfDiffTest {

    private static final String RESULTS_A = """
            [
              {
                "benchmark": "org.simdjson.benchmark.dom.ParseBenchmark.parse",
                "mode": "thrpt",
                "params": { "file": "twitter.json" },
                "primaryMetric": { "score": 100.0 }
              },
              {
                "benchmark": "org.simdjson.benchmark.dom.ParseBenchmark.parse",
                "mode": "thrpt",
                "params": { "file": "numbers.json" },
                "primaryMetric": { "score": 200.0 }
              }
            ]""";

    private static final String RESULTS_B = """
            [
              {
                "benchmark": "org.simdjson.benchmark.dom.ParseBenchmark.parse",
                "mode": "thrpt",
                "params": { "file": "twitter.json" },
                "primaryMetric": { "score": 80.0 }
              },
              {
                "benchmark": "org.simdjson.benchmark.dom.ParseBenchmark.parse",
                "mode": "thrpt",
                "params": { "file": "numbers.json" },
                "primaryMetric": { "score": 210.0 }
              }
            ]""";

    @Test
    void parsesJmhResults() throws IOException {
        Path file = writeTemp("results-a.json", RESULTS_A);
        Map<String, Double> throughputs = RegressionReport.readThroughputs(file);
        assertEquals(2, throughputs.size());
        assertEquals(100.0, throughputs.get("org.simdjson.benchmark.dom.ParseBenchmark.parse(file=twitter.json)"));
    }

    @Test
    void detectsRegression() {
        Comparison comparison = PerfDiff.compare(
                Map.of("bench(file=a)", 100.0),
                Map.of("bench(file=a)", 80.0));
        assertTrue(comparison.hasRegression());
        List<String> report = comparison.report();
        assertTrue(report.stream().anyMatch(line -> line.contains("REGRESSION")));
        assertTrue(report.get(report.size() - 1).contains("1 regression"));
    }

    @Test
    void doesNotFlagSmallVariance() {
        Comparison comparison = PerfDiff.compare(
                Map.of("bench(file=a)", 100.0),
                Map.of("bench(file=a)", 98.0));
        assertFalse(comparison.hasRegression());
    }

    @Test
    void flagsImprovement() {
        Comparison comparison = PerfDiff.compare(
                Map.of("bench(file=a)", 100.0),
                Map.of("bench(file=a)", 150.0));
        assertFalse(comparison.hasRegression());
        assertTrue(comparison.report().stream().anyMatch(line -> line.contains("improvement")));
    }

    @Test
    void reportsMissingKeys() {
        Comparison comparison = PerfDiff.compare(
                Map.of("bench(file=a)", 100.0, "bench(file=b)", 100.0),
                Map.of("bench(file=a)", 100.0, "bench(file=c)", 100.0));
        List<String> missing = comparison.missingKeys();
        assertEquals(2, missing.size());
        assertTrue(missing.stream().anyMatch(m -> m.contains("file=b") && m.contains("missing from new")));
        assertTrue(missing.stream().anyMatch(m -> m.contains("file=c") && m.contains("missing from reference")));
    }

    @Test
    void comparesFilesEndToEnd() throws IOException {
        Path reference = writeTemp("results-ref.json", RESULTS_A);
        Path newer = writeTemp("results-new.json", RESULTS_B);
        Map<String, Double> ref = RegressionReport.readThroughputs(reference);
        Map<String, Double> now = RegressionReport.readThroughputs(newer);
        Comparison comparison = new Comparison(ref, now);
        // twitter regressed 100 -> 80; numbers improved 200 -> 210.
        assertTrue(comparison.hasRegression());
        assertEquals(2, comparison.commonKeys().size());
    }

    @Test
    void derivesUpstreamSiblingName() {
        Path derived = PerfDiff.siblingUpstream(Path.of("build/results/jmh/results.json"));
        assertEquals(Path.of("build/results/jmh/results-upstream.json"), derived);
    }

    private static Path writeTemp(String name, String content) throws IOException {
        Path dir = Files.createTempDirectory("perfdiff-test");
        Path file = dir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    /** Keeps the LinkedHashMap import meaningful for the report ordering assertions. */
    static Map<String, Double> ordered() {
        return new LinkedHashMap<>();
    }
}