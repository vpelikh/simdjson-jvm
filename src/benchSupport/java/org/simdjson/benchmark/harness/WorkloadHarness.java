package org.simdjson.benchmark.harness;

import org.simdjson.benchmark.harness.DiffResults.BenchmarkValidationException;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Shared plumbing for the workload benchmarks (the Java equivalent of the C++
 * {@code json_benchmark::runner_base} / {@code file_runner} / {@code string_runner} stack).
 *
 * <p>The C++ harness runs a "reference" implementation (usually DOM) and the implementation under
 * test (usually on-demand) through the same workload, then diffs their results with
 * {@code diff_results}. This class provides the Java counterpart:
 * <ul>
 *   <li>{@link #reference} computes the expected result once (via the DOM API, the port's simplest
 *       correctness oracle);</li>
 *   <li>{@link #validate} compares an implementation's result against that oracle, failing the
 *       benchmark with a clear message if they differ.</li>
 * </ul>
 *
 * <p>Benchmarks call {@code validate} in {@code @Setup} so an incorrect on-demand implementation
 * cannot be reported as "fast". Each workload also exposes the result it produced so a
 * {@code @TearDown(Level.Iteration)} can re-check it against the oracle.
 */
public final class WorkloadHarness {

    private WorkloadHarness() {
        // utility class
    }

    /** The result of running one workload implementation once. */
    public record RunResult(Object value, long items) {
    }

    /**
     * Compute the reference result once and cache it, so validation costs nothing per iteration.
     *
     * @param supplier the reference (DOM) implementation
     * @param <T> the result type
     * @return a lazily-validated reference holder
     */
    public static <T> Reference<T> reference(Supplier<T> supplier) {
        return new Reference<>(supplier);
    }

    /** A lazy holder for the reference result. */
    public static final class Reference<T> {
        private final Supplier<T> supplier;
        private T value;
        private boolean computed;

        Reference(Supplier<T> supplier) {
            this.supplier = supplier;
        }

        /** The reference value, computing it on first access. */
        public T get() {
            if (!computed) {
                value = supplier.get();
                computed = true;
            }
            return value;
        }

        /** Compare {@code actual} against the reference using the given flags. */
        public void validate(Object actual, DiffResults.DiffFlags flags) {
            T expected = get();
            if (expected instanceof List<?> expectedList && actual instanceof List<?> actualList) {
                DiffResults.diffLists(actualList, expectedList, flags);
            } else if (expected instanceof long[] expectedArray && actual instanceof long[] actualArray) {
                DiffResults.diffLongArrays(actualArray, expectedArray);
            } else if (expected instanceof int[] expectedArray && actual instanceof int[] actualArray) {
                if (!java.util.Arrays.equals(expectedArray, actualArray)) {
                    throw new BenchmarkValidationException(
                            "int[] differs (got " + java.util.Arrays.toString(actualArray)
                                    + ", expected " + java.util.Arrays.toString(expectedArray) + ")");
                }
            } else if (expected instanceof double[] expectedArray && actual instanceof double[] actualArray) {
                if (expectedArray.length != actualArray.length) {
                    throw new BenchmarkValidationException(
                            "array length differs (got " + actualArray.length + ", expected "
                                    + expectedArray.length + ")");
                }
                for (int i = 0; i < expectedArray.length; i++) {
                    DiffResults.diffDouble(actualArray[i], expectedArray[i]);
                }
            } else {
                DiffResults.checkResult(actual, expected, flags);
            }
        }
    }

    /** A sink for throughput metrics (the harness analogue of {@code items_per_iteration()}). */
    public static final class Meter {
        private long items;
        private long bytes;

        public void addItems(long n) {
            items += n;
        }

        public void addBytes(long n) {
            bytes += n;
        }

        public long items() {
            return items;
        }

        public long bytes() {
            return bytes;
        }

        public void reset() {
            items = 0;
            bytes = 0;
        }
    }

    /** Build a mutable result list, for the workloads that emit vectors. */
    public static <T> List<T> newList() {
        return new ArrayList<>();
    }

    /**
     * Check a document stream's terminal error code.
     *
     * <p>A multi-document stream reports {@link org.simdjson.ErrorCode#EMPTY} at its normal end, so a
     * benchmark must not treat that as a failure. Only fatal errors mean the stream is broken.
     *
     * @param error the stream's {@code error()} value (may be {@code null})
     * @param what a label used in the thrown message (e.g. the benchmark name)
     */
    public static void checkStreamError(Object error, String what) {
        if (error == null) {
            return;
        }
        if (error instanceof org.simdjson.ErrorCode code) {
            if (code.isFatal()) {
                throw new IllegalStateException(what + ": stream error: " + code);
            }
            return;
        }
        throw new BenchmarkValidationException(what + ": unexpected stream error type: " + error);
    }

    /**
     * Normalise a JMH {@code @Param} field to a usable value.
     *
     * <p>JMH populates {@code @Param} fields before {@code @Setup}, but a benchmark can also be
     * driven directly (by the {@code benchTest} validation suite), where the field is still
     * {@code null}. Returning the documented default in that case keeps {@code setup()} — and the
     * reference validation it performs — working outside JMH.
     *
     * @param value the possibly-null parameter
     * @param fallback the default to use when {@code value} is null or blank
     */
    public static String defaultParam(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}