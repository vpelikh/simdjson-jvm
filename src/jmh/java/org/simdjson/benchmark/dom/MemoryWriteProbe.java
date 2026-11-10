package org.simdjson.benchmark.dom;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.TimeUnit;

/**
 * Is a native-segment 64-bit tape write slower than a plain {@code long[]} store? Stage 2 writes one
 * (sometimes two) {@code uint64_t} tape entries per JSON token, so if FFM stores carry real
 * per-access overhead a heap-backed tape would be a genuine win. This probe decides that cleanly,
 * the same way the earlier byte-<em>read</em> probe settled the read side.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class MemoryWriteProbe {

    private static final int N = 4096;

    private Arena arena;
    private MemorySegment segment;
    private long[] heap;

    @Setup(Level.Trial)
    public void setup() {
        arena = Arena.ofConfined();
        segment = arena.allocate((long) N * Long.BYTES);
        heap = new long[N];
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        arena.close();
    }

    @Benchmark
    public void segmentWrite(Blackhole bh) {
        for (int i = 0; i < N; i++) {
            segment.set(ValueLayout.JAVA_LONG, (long) i * Long.BYTES, i);
        }
        bh.consume(segment.get(ValueLayout.JAVA_LONG, 0));
    }

    @Benchmark
    public void heapWrite(Blackhole bh) {
        long[] h = heap;
        for (int i = 0; i < N; i++) {
            h[i] = i;
        }
        bh.consume(h[0]);
    }
}