package org.simdjson.benchmark;

import org.junit.jupiter.api.Test;
import org.simdjson.benchmark.baseline.CppBaselineComparison;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the C++ baseline comparison tool (the same-hardware cross-implementation check).
 */
class CppBaselineComparisonTest {

    private static final String SAMPLE = """
            build/benchmark-data/twitter.json iters=3000 checksum=3000 3.497 GB/s
            build/benchmark-data/citm_catalog.json iters=3000 checksum=3000 4.090 GB/s
            load failed for build/benchmark-data/missing.json: IO_ERROR: Error reading the file.
            build/benchmark-data/numbers.json iters=3000 checksum=0 1.335 GB/s
            """;

    @Test
    void parsesValidBaselineLinesAndSkipsDiagnostics() {
        Map<String, CppBaselineComparison.Baseline> baselines =
                CppBaselineComparison.parseBaseline(SAMPLE);
        assertEquals(3, baselines.size(), "the 'load failed' line must be skipped");
        assertTrue(baselines.containsKey("twitter.json"));
        assertEquals(3000, baselines.get("twitter.json").iterations());
        assertEquals(3.497, baselines.get("twitter.json").gigabytesPerSecond(), 1e-9);
        assertEquals(0, baselines.get("numbers.json").checksum());
    }

    @Test
    void extractsJmhParameterValue() {
        assertEquals("twitter.json",
                CppBaselineComparison.paramValue(
                        "org.simdjson.benchmark.dom.ParseBenchmark.parse(file=twitter.json)", "file"));
        assertEquals("1",
                CppBaselineComparison.paramValue(
                        "a.b.C.parse(batchSize=1, file=x.json)", "batchSize"));
        assertNull(CppBaselineComparison.paramValue("a.b.C.run", "file"));
    }

    @Test
    void convertsJmhOpsPerSecondToGigabytesPerSecond() {
        Map<String, Double> jmh = new LinkedHashMap<>();
        jmh.put("org.simdjson.benchmark.dom.ParseBenchmark.parse(file=twitter.json)", 1000.0);
        // A different benchmark method must be ignored.
        jmh.put("org.simdjson.benchmark.dom.ParseBenchmark.parsePadded(file=twitter.json)", 999.0);
        Map<String, Long> sizes = Map.of("twitter.json", 2_000_000L);

        Map<String, Double> gbs = CppBaselineComparison.javaGigabytesPerSecond(jmh, sizes);
        assertEquals(1, gbs.size());
        // 1000 ops/s * 2e6 bytes = 2e9 bytes/s = 2 GB/s.
        assertEquals(2.0, gbs.get("twitter.json"), 1e-9);
    }

    @Test
    void rendersComparisonTableWithRatio() {
        Map<String, CppBaselineComparison.Baseline> baselines = new LinkedHashMap<>();
        baselines.put("twitter.json", new CppBaselineComparison.Baseline("twitter.json", 3000, 3000, 4.0));
        Map<String, Double> javaGbs = Map.of("twitter.json", 1.0);
        Map<String, Long> sizes = Map.of("twitter.json", 631515L);

        String report = CppBaselineComparison.report(baselines, javaGbs, sizes);
        assertTrue(report.contains("C++ GB/s"));
        assertTrue(report.contains("Java GB/s"));
        assertTrue(report.contains("0.25x"), "1.0 / 4.0 should render as 0.25x: " + report);
    }

    @Test
    void rendersNwhenJavaResultMissing() {
        Map<String, CppBaselineComparison.Baseline> baselines = new LinkedHashMap<>();
        baselines.put("only-cpp.json", new CppBaselineComparison.Baseline("only-cpp.json", 10, 0, 2.5));
        String report = CppBaselineComparison.report(baselines, Map.of(), Map.of("only-cpp.json", 100L));
        assertTrue(report.contains("n/a"));
    }
}