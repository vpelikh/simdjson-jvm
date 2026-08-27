package org.simdjson.benchmark.benchfeatures;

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
import org.simdjson.benchmark.harness.JsonStats;
import org.simdjson.dom.Document;
import org.simdjson.dom.DomElement;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/benchfeatures.cpp}, the feature-attribution analysis.
 *
 * <p>The C++ tool parses a family of crafted JSON files ({@code generated/*-structurals.json},
 * {@code utf-8.json}, {@code escape.json} and their {@code -miss} variants) and derives the stage-1
 * cost of each block feature (empty block, 1-7/8-15/16+ structural blocks, UTF-8, escapes) from the
 * difference in parse time between the "feature present" and "feature absent" files. It can run
 * stage 1 only ({@code -s stage1}), which is the measurement the per-block cost analysis uses, or
 * both stages ({@code -s all}).
 *
 * <p>The C++ analysis further uses hardware performance counters (branch misses, cycles) via the
 * {@code counters} library. JMH has no portable counter access, so this port keeps the timing half
 * of the analysis (which is what the C++ tool prints on hosts without event support) and reports
 * per-file throughput. The derived per-block costs are pure arithmetic over these numbers and are
 * exposed by {@code FeatureReport} rather than computed inside the benchmark.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class BenchFeaturesBenchmark {

    @Param({"0-structurals", "7-structurals", "15-structurals", "23-structurals",
            "utf-8", "escape"})
    public String feature;

    @Param({"plain", "miss"})
    public String variant;

    /** {@code stage1} corresponds to the C++ {@code -s stage1}; {@code all} to {@code -s all}. */
    @Param({"stage1", "all"})
    public String stage;

    private byte[] bytes;
    private Arena arena;
    private MemorySegment segment;
    private DomParserImpl impl;
    private Document doc;
    private JsonStats stats;

    @Setup(Level.Trial)
    public void setup() {
        bytes = featureBytes(feature, variant);
        arena = Arena.ofConfined();
        segment = arena.allocate(bytes.length + 64L);
        MemorySegment.copy(bytes, 0, segment, ValueLayout.JAVA_BYTE, 0, bytes.length);
        impl = new DomParserImpl(Math.max(bytes.length + 64L, 1L << 20), 1024);
        doc = new Document();
        ErrorCode err = doc.allocate(bytes.length + 64L);
        if (err != ErrorCode.SUCCESS) {
            throw new IllegalStateException("document allocate failed: " + err);
        }
        impl.setDoc(doc);
        // Run stage 1 once to obtain the structural indexes, then compute the block statistics
        // (port of benchmarker.h json_stats), which the FeatureReport analysis consumes.
        if (impl.stage1(segment, bytes.length, Stage1Mode.REGULAR) != ErrorCode.SUCCESS) {
            throw new IllegalStateException("stage1 failed during setup");
        }
        MemorySegment indexes = impl.structuralIndexes();
        int n = impl.nStructuralIndexes();
        long[] copy = new long[n];
        for (int i = 0; i < n; i++) {
            copy[i] = Integer.toUnsignedLong(indexes.get(ValueLayout.JAVA_INT, (long) i * Integer.BYTES));
        }
        stats = JsonStats.of(bytes, bytes.length, copy, n);
    }

    /** The block statistics of the current feature file (port of {@code benchmarker.h json_stats}). */
    public JsonStats stats() {
        return stats;
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        impl.close();
        doc.close();
        arena.close();
    }

    @Benchmark
    public long parse(Blackhole bh) {
        long result;
        if ("stage1".equals(stage)) {
            ErrorCode err = impl.stage1(segment, bytes.length, Stage1Mode.REGULAR);
            if (err != ErrorCode.SUCCESS) {
                throw new IllegalStateException("stage1 failed: " + err);
            }
            result = impl.nStructuralIndexes();
        } else {
            ErrorCode err = impl.parse(segment, bytes.length, doc);
            if (err != ErrorCode.SUCCESS) {
                throw new IllegalStateException("parse failed: " + err);
            }
            result = eval(doc);
        }
        bh.consume(result);
        return result;
    }

    /** Touch the parsed document so the two-stage pipeline cannot be dead-code eliminated. */
    private static long eval(Document target) {
        // Mirror the C++ feature benchmark: it only needs the parse to happen. Reading the tape
        // size is a cheap, always-valid way to observe the result.
        return target.tape().byteSize();
    }

    /**
     * Return the bytes for one generated feature file, preferring a real file from the benchmark
     * data directory and falling back to the in-process generator (port of
     * {@code genfeaturejson.rb}).
     */
    public static byte[] featureBytes(String feature, String variant) {
        String name = variant.equals("miss") ? feature + "-miss.json" : feature + ".json";
        try {
            java.nio.file.Path path = BenchmarkData.resolve(name);
            return java.nio.file.Files.readAllBytes(path);
        } catch (RuntimeException | java.io.IOException e) {
            // Fall through to the generator.
        }
        for (FeatureJsonGenerator.Family family : FeatureJsonGenerator.all()) {
            if (family.name().equals(feature)) {
                FeatureJsonGenerator.Files files = family.generate();
                return variant.equals("miss") ? files.miss() : files.half();
            }
        }
        throw new IllegalArgumentException("unknown feature: " + feature);
    }

    /** Unused import guard so the DomElement import stays meaningful for future analysis. */
    static void unused(DomElement element) {
        // no-op
    }
}