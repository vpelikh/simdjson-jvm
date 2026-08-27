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
import org.simdjson.PaddedInput;
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;

import java.util.concurrent.TimeUnit;

/**
 * End-to-end DOM parse throughput.
 *
 * <p>Port of {@code benchmark/dom/parse.cpp}: load a JSON file once, then repeatedly parse it and
 * report throughput. The C++ tool's {@code -u} flag (parse without padding, no padded copy) maps to
 * {@link #parseUnpadded}; the padded default maps to {@link #parse}. Stage-1-only measurement lives
 * in {@link Stage1Benchmark}.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class ParseBenchmark {

    /** simdjson's overshoot padding; kept local so the JMH source set needs no internals. */
    static final int PADDING = 64;

    /** Which corpus file to parse. */
    @Param({"twitter.json", "citm_catalog.json", "gsoc-2018.json", "numbers.json"})
    public String file;

    private byte[] bytes;
    private byte[] paddedBytes;
    private DomParser parser;

    @Setup(Level.Trial)
    public void setup() {
        bytes = BenchmarkData.loadBytes(file);
        paddedBytes = new byte[bytes.length + PADDING];
        System.arraycopy(bytes, 0, paddedBytes, 0, bytes.length);
        parser = new DomParser(Math.max(bytes.length + PADDING, 1 << 20));
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        parser.close();
    }

    /** Parse the whole document with the DOM API (the default {@code parse.cpp} measurement). */
    @Benchmark
    public long parse(Blackhole bh) {
        DomElement root = parser.parse(bytes, bytes.length);
        long size = rootSize(root);
        bh.consume(size);
        return size;
    }

    /**
     * Parse the document via a {@link PaddedInput} that owns its padded copy, mirroring the C++
     * {@code parser.parse(padded_string)} call in {@code parse.cpp}.
     */
    @Benchmark
    public long parsePadded(Blackhole bh) {
        try (PaddedInput padded = PaddedInput.of(bytes)) {
            DomElement root = parser.parse(padded);
            long size = rootSize(root);
            bh.consume(size);
            return size;
        }
    }

    /**
     * Parse without letting the parser copy into its padded buffer: the caller supplies the padding
     * ({@code parse.cpp -u} / {@code parse_unpadded}).
     */
    @Benchmark
    public long parseUnpadded(Blackhole bh) {
        DomElement root = parser.parse(paddedBytes, 0, bytes.length, false);
        long size = rootSize(root);
        bh.consume(size);
        return size;
    }

    private static long rootSize(DomElement root) {
        if (root.isArray()) {
            return root.getArray().size();
        }
        if (root.isObject()) {
            return root.getObject().size();
        }
        return 1;
    }
}