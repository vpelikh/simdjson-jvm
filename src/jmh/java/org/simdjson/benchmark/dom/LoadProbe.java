package org.simdjson.benchmark.dom;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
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
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.lang.foreign.MemorySegment;
import java.util.concurrent.TimeUnit;

/**
 * Is {@code ByteVector.fromArray(byte[], off)} faster than {@code ByteVector.fromMemorySegment} on a
 * heap-backed segment? Stage 1 loads one vector per 16 bytes via the segment path (the input is a
 * heap {@code byte[]} wrapped with {@code MemorySegment.ofArray}). If the array load is materially
 * faster, a byte[]-input stage-1 sweep is worth the refactor.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class LoadProbe {

    private static final VectorSpecies<Byte> SP = ByteVector.SPECIES_PREFERRED;
    private static final int N = 1 << 20;

    private byte[] bytes;
    private MemorySegment seg;

    @Setup(Level.Trial)
    public void setup() {
        bytes = new byte[N];
        for (int i = 0; i < N; i++) {
            bytes[i] = (byte) (i & 0x7f);
        }
        seg = MemorySegment.ofArray(bytes);
    }

    @Benchmark
    public long fromArray(Blackhole bh) {
        long acc = 0;
        for (int i = 0; i + SP.length() <= N; i += SP.length()) {
            ByteVector v = ByteVector.fromArray(SP, bytes, i);
            acc += v.compare(VectorOperators.LT, (byte) 0).toLong();
        }
        return acc;
    }

    @Benchmark
    public long fromSegment(Blackhole bh) {
        long acc = 0;
        for (int i = 0; i + SP.length() <= N; i += SP.length()) {
            ByteVector v = ByteVector.fromMemorySegment(SP, seg, i, java.nio.ByteOrder.nativeOrder());
            acc += v.compare(VectorOperators.LT, (byte) 0).toLong();
        }
        return acc;
    }
}