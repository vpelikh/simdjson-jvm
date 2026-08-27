package org.simdjson.benchmark.harness;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Result-comparison utilities shared by the workload benchmarks.
 *
 * <p>Port of the C++ {@code json_benchmark/diff_results.h} family: {@code diff_flags},
 * {@code result_differ} and the {@code diff_results} entry point. In C++ the differ reports a
 * mismatch through {@code benchmark::State::SkipWithError}; in JMH the equivalent is to fail the
 * benchmark with a {@link BenchmarkValidationException}, which aborts the run with a clear message
 * rather than silently reporting an incorrect implementation as fast.
 *
 * <p>This is the harness that makes the port's benchmarks <em>correctness-checking</em> as well as
 * timing: an implementation cannot "win" by returning garbage. The JMH variants use
 * {@link #checkResult} to compare a workload's output against a reference implementation's output.
 */
public final class DiffResults {

    private DiffResults() {
        // utility class
    }

    /** How strictly to compare results. Port of {@code json_benchmark::diff_flags}. */
    public enum DiffFlags {
        /** Exact comparison. */
        NONE,
        /** Floats are compared with an ULP tolerance (C++ {@code IMPRECISE_FLOATS}). */
        IMPRECISE_FLOATS
    }

    /**
     * Thrown when a benchmark's result does not match the reference result.
     */
    public static final class BenchmarkValidationException extends RuntimeException {
        public BenchmarkValidationException(String message) {
            super(message);
        }
    }

    /** Compare two scalars, throwing on mismatch. */
    public static <T, U> boolean diffResults(T result, U reference, DiffFlags flags) {
        if (flags == DiffFlags.IMPRECISE_FLOATS && result instanceof Double a && reference instanceof Double b) {
            return diffDouble(a, b);
        }
        if (!Objects.equals(result, reference)) {
            throw new BenchmarkValidationException(
                    "result incorrect: " + result + " ... reference: " + reference);
        }
        return true;
    }

    /** Compare two doubles with a ULP tolerance (port of {@code f64_ulp_dist} / {@code result_differ<double>}). */
    public static boolean diffDouble(double result, double reference) {
        if (result == reference) {
            return true;
        }
        long ulp = f64UlpDist(result, reference);
        if (ulp <= 4) {
            return true;
        }
        throw new BenchmarkValidationException(
                "result incorrect: " + result + " ... reference: " + reference
                        + " (ulp distance " + ulp + ")");
    }

    /** Absolute ULP distance between two doubles (port of {@code result_differ<double>::f64_ulp_dist}). */
    public static long f64UlpDist(double a, double b) {
        long ua = Double.doubleToRawLongBits(a);
        long ub = Double.doubleToRawLongBits(b);
        if (ub != Long.MIN_VALUE && (ub ^ ua) >= 0) {
            return ua >= ub ? ua - ub : ub - ua;
        }
        // Different signs: zero-crossing distance.
        return ua + ub;
    }

    /** Compare two lists element-wise; a length mismatch reports the first missing/extra element. */
    public static <T, U> boolean diffLists(List<T> result, List<U> reference, DiffFlags flags) {
        Iterator<T> resultIter = result.iterator();
        Iterator<U> referenceIter = reference.iterator();
        while (resultIter.hasNext() && referenceIter.hasNext()) {
            if (!diffResults(resultIter.next(), referenceIter.next(), flags)) {
                return false;
            }
        }
        if (resultIter.hasNext()) {
            throw new BenchmarkValidationException(
                    "extra results (got " + result.size() + ", expected " + reference.size()
                            + "): first extra element: " + resultIter.next());
        }
        if (referenceIter.hasNext()) {
            throw new BenchmarkValidationException(
                    "missing results (got " + result.size() + ", expected " + reference.size()
                            + "): first missing element: " + referenceIter.next());
        }
        return true;
    }

    /** Compare two maps (insertion-order-independent). */
    public static <K, V, W> boolean diffMaps(Map<K, V> result, Map<K, W> reference, DiffFlags flags) {
        TreeMap<K, V> left = new TreeMap<>(result);
        TreeMap<K, W> right = new TreeMap<>(reference);
        if (!left.keySet().equals(right.keySet())) {
            throw new BenchmarkValidationException(
                    "map keys differ (got " + left.size() + ", expected " + right.size() + ")");
        }
        for (Map.Entry<K, V> entry : left.entrySet()) {
            K key = entry.getKey();
            Object referenceValue = right.get(key);
            Object actual = entry.getValue();
            if (flags == DiffFlags.IMPRECISE_FLOATS && referenceValue instanceof Map<?, ?> rm && actual instanceof Map<?, ?> am) {
                diffMaps((Map<Object, Object>) am, (Map<Object, Object>) rm, flags);
            } else {
                diffResults(actual, referenceValue, flags);
            }
        }
        return true;
    }

    /** Compare two {@code long[]} arrays exactly. */
    public static boolean diffLongArrays(long[] result, long[] reference) {
        if (!Arrays.equals(result, reference)) {
            int n = Math.min(result.length, reference.length);
            for (int i = 0; i < n; i++) {
                if (result[i] != reference[i]) {
                    throw new BenchmarkValidationException(
                            "result incorrect at index " + i + ": " + result[i]
                                    + " ... reference: " + reference[i]);
                }
            }
            throw new BenchmarkValidationException(
                    "array length differs (got " + result.length + ", expected " + reference.length + ")");
        }
        return true;
    }

    /**
     * Convenience entry point: compare a workload's result to the reference DOM result and fail the
     * benchmark on mismatch.
     */
    public static <T, U> void checkResult(T result, U reference, DiffFlags flags) {
        diffResults(result, reference, flags);
    }
}