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
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import org.simdjson.benchmark.harness.BenchmarkData;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/get_corpus_benchmark.cpp}: measure raw corpus loading throughput
 * (the {@code padded_string::load} cost), independent of parsing.
 *
 * <p>The C++ tool loads a file repeatedly and reports min/mean/max GB/s. Here the load is timed by
 * JMH: the benchmark reads the file into a fresh {@code byte[]} each iteration and returns the byte
 * count so the result cannot be optimized away. See {@link #readBytes()} for the equivalent of
 * {@code padded_string::load}; {@link #readPadded()} additionally builds the port's padded copy.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class CorpusBenchmark {

    private Path path;

    @Setup(Level.Trial)
    public void setup() {
        path = BenchmarkData.resolve(BenchmarkData.GSOC_2018_JSON);
    }

    /** Raw file read into a heap array (the closest analogue of {@code padded_string::load}). */
    @Benchmark
    public int readBytes(Blackhole bh) throws IOException {
        byte[] data = Files.readAllBytes(path);
        bh.consume(data);
        return data.length;
    }

    /** File read plus the port's padded copy ({@code PaddedString.load}). */
    @Benchmark
    public int readPadded(Blackhole bh) {
        try (org.simdjson.PaddedString padded = org.simdjson.PaddedString.load(path)) {
            int length = padded.length();
            bh.consume(length);
            return length;
        }
    }
}