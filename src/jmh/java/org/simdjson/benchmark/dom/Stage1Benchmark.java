package org.simdjson.benchmark.dom;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import org.simdjson.ErrorCode;
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.dom.Document;
import org.simdjson.dom.DomParser;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.TimeUnit;

/**
 * Stage-1 (structural indexing) throughput, plus smaller parse sub-kernels.
 *
 * <p>Port of the {@code parse.cpp -s stage1} mode: "Stop after find_structural_bits." This isolates
 * the SIMD structural-indexing kernel from stage 2 (tape building) so vectorization changes can be
 * measured directly, which is what the tuning workflow needs.
 *
 * <p>It also provides a wire-level comparison point for the "128-bit vs 256-bit lanes" tuning task:
 * run this benchmark with {@code -Djdk.incubator.vector.VECTOR_BITS=128} (or {@code 256} / {@code 512})
 * to compare host-vector-width configurations. See {@code VectorWidthBenchmark} for a harness that
 * selects the best width automatically.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class Stage1Benchmark {

    @Param({"twitter.json", "citm_catalog.json", "gsoc-2018.json", "numbers.json"})
    public String file;

    private byte[] bytes;
    private Arena arena;
    private MemorySegment segment;
    private DomParserImpl impl;
    private Document doc;
    private byte[] padded;

    @Setup(Level.Trial)
    public void setup() {
        bytes = BenchmarkData.loadBytes(file);
        padded = new byte[bytes.length + 64];
        System.arraycopy(bytes, 0, padded, 0, bytes.length);
        arena = Arena.ofConfined();
        segment = arena.allocate(bytes.length + 64L);
        MemorySegment.copy(padded, 0, segment, ValueLayout.JAVA_BYTE, 0, padded.length);
        impl = new DomParserImpl(Math.max(bytes.length + 64L, 1L << 20), 1024);
        doc = new Document();
        ErrorCode err = doc.allocate(bytes.length + 64L);
        if (err != ErrorCode.SUCCESS) {
            throw new IllegalStateException("document allocate failed: " + err);
        }
        impl.setDoc(doc);
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        impl.close();
        doc.close();
        arena.close();
    }

    /** Run stage 1 only: fill the structural indexes ({@code parse.cpp -s stage1}). */
    @Benchmark
    public int stage1(Blackhole bh) {
        ErrorCode err = impl.stage1(segment, bytes.length, Stage1Mode.REGULAR);
        if (err != ErrorCode.SUCCESS) {
            throw new IllegalStateException("stage1 failed: " + err);
        }
        int n = impl.nStructuralIndexes();
        bh.consume(n);
        return n;
    }

    /** Run the full two-stage parse through the low-level implementation. */
    @Benchmark
    public long stage1And2(Blackhole bh) {
        ErrorCode err = impl.parse(segment, bytes.length, doc);
        if (err != ErrorCode.SUCCESS) {
            throw new IllegalStateException("parse failed: " + err);
        }
        // Touch the tape so the two-stage pipeline cannot be dead-code eliminated.
        long tapeBytes = doc.tape().byteSize();
        bh.consume(tapeBytes);
        return tapeBytes;
    }

    /** Compare against the high-level parser for the same input (sanity floor). */
    @Benchmark
    public int highLevelParse(Blackhole bh) {
        try (DomParser parser = new DomParser(bytes.length + 64)) {
            org.simdjson.dom.DomElement root = parser.parse(bytes, bytes.length);
            int size = root.isArray() ? root.getArray().size() : root.getObject().size();
            bh.consume(size);
            return size;
        }
    }
}