package org.simdjson.benchmark.domapi;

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
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;

import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/bench_parse_call.cpp}: the cost of the parse entry point itself, plus
 * the minify fast path and the empty-array edge case.
 *
 * <p>The C++ file measures {@code parser.parse(docdata)} with a pre-allocated parser (so the loop
 * contains no allocation), {@code simdjson::minify} on twitter/gsoc, and the empty-array parse
 * both with a persistent parser and with a freshly constructed one per iteration. Those map here
 * to {@link #parseTwitter}, {@link #parseGsoc}, {@link #minifyTwitter}, {@link #minifyGsoc},
 * {@link #parseEmptyArraySharedParser} and {@link #parseEmptyArrayFreshParser}.
 *
 * <p>The C++ error-code vs exception variants collapse into one Java path: the port always throws
 * {@link org.simdjson.SimdjsonError} on failure, so only the throwing form exists.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class ParseCallBenchmark {

    private static final byte[] EMPTY_ARRAY = {'[', ']'};

    private byte[] twitterBytes;
    private byte[] gsocBytes;
    private DomParser parser;

    // The minify fast path writes into a caller-provided destination and never builds a document.
    private java.lang.foreign.Arena arena;
    private java.lang.foreign.MemorySegment twitterSegment;
    private java.lang.foreign.MemorySegment gsocSegment;
    private java.lang.foreign.MemorySegment dstSegment;

    @Setup(Level.Trial)
    public void setup() {
        twitterBytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        gsocBytes = BenchmarkData.loadBytes(BenchmarkData.GSOC_2018_JSON);
        parser = new DomParser(Math.max(gsocBytes.length, twitterBytes.length) + 1024);
        arena = java.lang.foreign.Arena.ofConfined();
        twitterSegment = arena.allocate(gson(twitterBytes.length));
        gsocSegment = arena.allocate(gson(gsocBytes.length));
        java.lang.foreign.MemorySegment.copy(twitterBytes, 0, twitterSegment,
                java.lang.foreign.ValueLayout.JAVA_BYTE, 0, twitterBytes.length);
        java.lang.foreign.MemorySegment.copy(gsocBytes, 0, gsocSegment,
                java.lang.foreign.ValueLayout.JAVA_BYTE, 0, gsocBytes.length);
        dstSegment = arena.allocate(gson(gsocBytes.length * 2));
    }

    private static long gson(int len) {
        return len + 64L;
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        parser.close();
        arena.close();
    }

    /** {@code parse_twitter}: parse twitter.json with a reused, pre-allocated parser. */
    @Benchmark
    public int parseTwitter(Blackhole bh) {
        DomElement doc = parser.parse(twitterBytes, twitterBytes.length);
        int size = doc.getObject().size();
        bh.consume(size);
        return size;
    }

    /** {@code parse_gsoc}: parse gsoc-2018.json with a reused, pre-allocated parser. */
    @Benchmark
    public int parseGsoc(Blackhole bh) {
        DomElement doc = parser.parse(gsocBytes, gsocBytes.length);
        int size = doc.getObject().size();
        bh.consume(size);
        return size;
    }

    /** {@code fast_minify_twitter}: the {@code simdjson::minify} fast path. */
    @Benchmark
    public long minifyTwitter(Blackhole bh) {
        long n = org.simdjson.Simdjson.minify(twitterSegment, twitterBytes.length, dstSegment);
        bh.consume(n);
        return n;
    }

    /** {@code fast_minify_gsoc}: minify gsoc-2018.json. */
    @Benchmark
    public long minifyGsoc(Blackhole bh) {
        long n = org.simdjson.Simdjson.minify(gsocSegment, gsocBytes.length, dstSegment);
        bh.consume(n);
        return n;
    }

    /** {@code parser_parse_error_code}: parse {@code []} with a reused parser. */
    @Benchmark
    public int parseEmptyArraySharedParser(Blackhole bh) {
        DomElement doc = parser.parse(EMPTY_ARRAY, EMPTY_ARRAY.length);
        int size = doc.getArray().size();
        bh.consume(size);
        return size;
    }

    /** {@code document_parse_error_code}: parse {@code []} with a parser constructed per iteration. */
    @Benchmark
    public int parseEmptyArrayFreshParser(Blackhole bh) {
        try (DomParser fresh = new DomParser(1024)) {
            DomElement doc = fresh.parse(EMPTY_ARRAY, EMPTY_ARRAY.length);
            int size = doc.getArray().size();
            bh.consume(size);
            return size;
        }
    }
}