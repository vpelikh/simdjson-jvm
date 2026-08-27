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
import org.simdjson.StreamFormat;
import org.simdjson.benchmark.harness.JsonCorpus;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomDocumentStream;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandDocumentStream;
import org.simdjson.ondemand.OnDemandParser;

import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/bench_stream_formats.cpp}: compare every multi-document stream format
 * (NDJSON, newline-delimited, RFC 7464 JSON sequences, comma-delimited, single-array) across both
 * the DOM and on-demand stream APIs, at a fixed batch size.
 *
 * <p>The C++ file uses a 1 MiB batch size and a 128 MB target with 16-byte (small) and 4 KiB
 * (large) payloads. Reproducing 128 MB per corpus here would make the benchmark slow to set up, so
 * the target size is a JMH parameter defaulting to a smaller but still meaningful 16 MB; override
 * it with {@code -Pjmh.benchmarkParams} or by editing the {@link #targetBytes} parameter.
 *
 * <p>The C++ {@code bench_ondemand} sums each document's {@code id}; the DOM variant does the same
 * via {@code doc.at(0)}-style access. Both are reproduced.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class StreamFormatsBenchmark {

    /** C++ {@code BATCH_SIZE = 1 << 20}. */
    private static final long BATCH_SIZE = 1 << 20;

    /** The C++ target is 128 MB; a smaller default keeps the corpus setup fast. */
    @Param({"16777216"})
    public long targetBytes;

    @Param({"ndjson", "newlineDelimited", "jsonSequence", "commaDelimited", "commaDelimitedArray"})
    public String format;

    @Param({"small", "large"})
    public String payload;

    @Param({"dom", "ondemand"})
    public String impl;

    private byte[] bytes;
    private StreamFormat streamFormat;
    private DomParser domParser;
    private OnDemandParser onDemandParser;

    @Setup(Level.Trial)
    public void setup() {
        JsonCorpus.StreamKind kind = switch (format) {
            case "jsonSequence" -> JsonCorpus.StreamKind.JSON_SEQUENCE;
            case "commaDelimited" -> JsonCorpus.StreamKind.COMMA_DELIMITED;
            case "commaDelimitedArray" -> JsonCorpus.StreamKind.COMMA_DELIMITED_ARRAY;
            default -> JsonCorpus.StreamKind.NDJSON;
        };
        streamFormat = switch (format) {
            case "newlineDelimited" -> StreamFormat.NEWLINE_DELIMITED;
            case "jsonSequence" -> StreamFormat.JSON_SEQUENCE;
            case "commaDelimited" -> StreamFormat.COMMA_DELIMITED;
            case "commaDelimitedArray" -> StreamFormat.COMMA_DELIMITED_ARRAY;
            default -> StreamFormat.WHITESPACE_DELIMITED;
        };
        bytes = JsonCorpus.streamDataset(kind, "small".equals(payload), targetBytes).bytes();
        domParser = new DomParser(Math.max(bytes.length + 1024, 1 << 20));
        onDemandParser = new OnDemandParser(Math.max(bytes.length + 1024, 1 << 20));
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    @Benchmark
    public long stream(Blackhole bh) {
        long sum = "ondemand".equals(impl) ? runOnDemand() : runDom();
        bh.consume(sum);
        return sum;
    }

    /** Port of {@code bench_dom}: sum the {@code id} field of every document. */
    public long runDom() {
        long sum = 0;
        try (DomDocumentStream stream = domParser.parseMany(bytes, BATCH_SIZE, streamFormat)) {
            for (DomElement doc : stream) {
                sum += doc.getObject().atKey("id").getUint64();
            }
            WorkloadHarness.checkStreamError(stream.error(), "runDom");
        }
        return sum;
    }

    /** Port of {@code bench_ondemand}: sum the {@code id} field of every document. */
    public long runOnDemand() {
        long sum = 0;
        OnDemandDocumentStream stream = onDemandParser.iterateMany(bytes, BATCH_SIZE, streamFormat);
        for (OnDemandDocument doc : stream) {
            sum += doc.findField("id").getUint64();
        }
        WorkloadHarness.checkStreamError(stream.error(), "runOnDemand");
        return sum;
    }
}