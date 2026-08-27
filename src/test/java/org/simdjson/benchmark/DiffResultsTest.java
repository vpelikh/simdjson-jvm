package org.simdjson.benchmark;

import org.junit.jupiter.api.Test;
import org.simdjson.benchmark.harness.DiffResults;
import org.simdjson.benchmark.harness.DiffResults.BenchmarkValidationException;
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the port of {@code json_benchmark/diff_results.h}: exact, list, map and ULP comparison, and
 * the failure paths that make an incorrect implementation fail the benchmark.
 */
class DiffResultsTest {

    @Test
    void exactScalarMatchPasses() {
        assertTrue(DiffResults.diffResults(42, 42, DiffFlags.NONE));
        assertTrue(DiffResults.diffResults("abc", "abc", DiffFlags.NONE));
        assertTrue(DiffResults.diffResults(null, null, DiffFlags.NONE));
    }

    @Test
    void exactScalarMismatchFails() {
        BenchmarkValidationException e = assertThrows(BenchmarkValidationException.class,
                () -> DiffResults.diffResults(42, 43, DiffFlags.NONE));
        assertTrue(e.getMessage().contains("result incorrect"));
    }

    @Test
    void doubleUlpComparisonAllowsTinyDifferences() {
        // Adjacent doubles are within the ULP tolerance.
        double a = 1.0;
        double b = Math.nextUp(1.0);
        assertDoesNotThrow(() -> DiffResults.diffDouble(a, b));
    }

    @Test
    void doubleUlpComparisonRejectsLargeDifferences() {
        assertThrows(BenchmarkValidationException.class, () -> DiffResults.diffDouble(1.0, 2.0));
    }

    @Test
    void ulpDistanceIsSymmetric() {
        assertEquals(DiffResults.f64UlpDist(1.0, Math.nextUp(1.0)),
                DiffResults.f64UlpDist(Math.nextUp(1.0), 1.0));
        assertEquals(1, DiffResults.f64UlpDist(1.0, Math.nextUp(1.0)));
    }

    @Test
    void listComparisonDetectsExtraElements() {
        BenchmarkValidationException e = assertThrows(BenchmarkValidationException.class,
                () -> DiffResults.diffLists(List.of(1, 2, 3), List.of(1, 2), DiffFlags.NONE));
        assertTrue(e.getMessage().contains("extra results"));
    }

    @Test
    void listComparisonDetectsMissingElements() {
        BenchmarkValidationException e = assertThrows(BenchmarkValidationException.class,
                () -> DiffResults.diffLists(List.of(1, 2), List.of(1, 2, 3), DiffFlags.NONE));
        assertTrue(e.getMessage().contains("missing results"));
    }

    @Test
    void listComparisonMatchesEqualLists() {
        assertTrue(DiffResults.diffLists(List.of(1, 2, 3), List.of(1, 2, 3), DiffFlags.NONE));
    }

    @Test
    void mapComparisonIsOrderIndependent() {
        assertTrue(DiffResults.diffMaps(
                Map.of("a", 1.0, "b", 2.0),
                Map.of("b", 2.0, "a", 1.0),
                DiffFlags.NONE));
    }

    @Test
    void mapComparisonDetectsKeyMismatch() {
        assertThrows(BenchmarkValidationException.class,
                () -> DiffResults.diffMaps(Map.of("a", 1.0), Map.of("b", 1.0), DiffFlags.NONE));
    }

    @Test
    void longArrayComparison() {
        assertTrue(DiffResults.diffLongArrays(new long[]{1, 2, 3}, new long[]{1, 2, 3}));
        BenchmarkValidationException e = assertThrows(BenchmarkValidationException.class,
                () -> DiffResults.diffLongArrays(new long[]{1, 2, 4}, new long[]{1, 2, 3}));
        assertTrue(e.getMessage().contains("index 2"));
    }
}