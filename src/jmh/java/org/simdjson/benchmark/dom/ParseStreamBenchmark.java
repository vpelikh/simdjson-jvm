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
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomDocumentStream;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandDocumentStream;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.concurrent.TimeUnit;

/**
 * NDJSON / multi-document stream throughput.
 *
 * <p>Port of {@code benchmark/dom/parse_stream.cpp}: load one file containing many concatenated
 * documents, then measure {@code parse_many}/{@code iterate_many} throughput for a range of batch
 * sizes. The C++ tool sweeps {@code MIN_BATCH_SIZE..MAX_BATCH_SIZE} to find the best batch size;
 * here the sweep is a JMH {@link Param} so the report shows the per-batch-size curve directly.
 *
 * <p>Both the DOM stream ({@code DomParser.parseMany}) and the on-demand stream
 * ({@code OnDemandParser.iterateMany}) are measured, mirroring the C++ tool's two code paths. The
 * default corpus is {@code amazon_cellphones.ndjson}, matching
 * {@code json_benchmark::AMAZON_CELLPHONES_NDJSON}.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class ParseStreamBenchmark {

    /** Batch sizes to sweep (bytes). C++ sweeps 10 000 .. 10 000 000. */
    @Param({"10000", "100000", "1000000", "10000000"})
    public long batchSize;

    @Param({"amazon_cellphones.ndjson"})
    public String file;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;

    @Setup(Level.Trial)
    public void setup() {
        bytes = BenchmarkData.loadBytes(file);
        // A batch larger than the input is meaningless (there is no complete batch to hand out);
        // the C++ sweep's upper bound (10 MB) exceeds this file, so clamp it.
        batchSize = Math.min(batchSize, bytes.length);
        domParser = new DomParser(Math.max(bytes.length + 64L, 1 << 20));
        onDemandParser = new OnDemandParser(Math.max(bytes.length + 64L, 1 << 20));
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    /** DOM {@code parse_many} over the whole stream. */
    @Benchmark
    public long parseManyDom(Blackhole bh) {
        long count = 0;
        try (DomDocumentStream stream = domParser.parseMany(bytes, batchSize, StreamFormat.WHITESPACE_DELIMITED)) {
            for (DomElement doc : stream) {
                count += countFields(doc);
            }
            WorkloadHarness.checkStreamError(stream.error(), "parseManyDom");
        }
        bh.consume(count);
        return count;
    }

    /** On-demand {@code iterate_many}, fully walking each document. */
    @Benchmark
    public long iterateManyOnDemand(Blackhole bh) {
        long count = 0;
        OnDemandDocumentStream stream =
                onDemandParser.iterateMany(bytes, batchSize, StreamFormat.WHITESPACE_DELIMITED);
        for (OnDemandDocument doc : stream) {
            // The amazon_cellphones records are JSON arrays; touch element 0 so iteration cannot
            // be elided. The C++ parse_stream tool only counts documents, but reading a field makes
            // the measurement meaningful for the on-demand path.
            OnDemandValue value = doc.at(0);
            count += value.getString().length();
        }
        WorkloadHarness.checkStreamError(stream.error(), "iterateManyOnDemand");
        bh.consume(count);
        return count;
    }

    /** The default batch size, i.e. the plain {@code parseMany(buf)} call. */
    @Benchmark
    public long parseManyDefaultBatch(Blackhole bh) {
        long count = 0;
        try (DomDocumentStream stream = domParser.parseMany(bytes)) {
            for (DomElement doc : stream) {
                count += countFields(doc);
            }
        }
        bh.consume(count);
        return count;
    }

    private static long countFields(DomElement doc) {
        if (doc.isObject()) {
            return doc.getObject().size();
        }
        if (doc.isArray()) {
            return doc.getArray().size();
        }
        return 1;
    }

    /** Exposes the library default batch size for documentation/tests. */
    public static long defaultBatchSize() {
        return SimdjsonConstants.DEFAULT_BATCH_SIZE;
    }
}