package org.simdjson.benchmark.workload;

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
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;
import org.simdjson.benchmark.harness.JsonCorpus;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomDocumentStream;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandArray;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandDocumentStream;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/amazon_cellphones/} and {@code benchmark/large_amazon_cellphones/}:
 * aggregate per-brand cumulative rating ({@code rating * totalReviews}) and review counts over the
 * NDJSON cell-phone records, skipping the header row.
 *
 * <p>{@code cellphones}: single <code>amazon_cellphones.ndjson</code> file, positional access at
 * columns 1, 5 and 7; reference {@code amazon_cellphones/simdjson_dom.h}, under test
 * {@code amazon_cellphones/simdjson_ondemand.h}.
 *
 * <p>{@code large}: 10 MB concatenation of the same records (dropping the header from every copy),
 * reference {@code large_amazon_cellphones/simdjson_dom.h}, under test
 * {@code large_amazon_cellphones/simdjson_ondemand.h}, which iterates each document's array and
 * reads columns 1, 5 and 7 by position.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class AmazonCellphonesBenchmark {

    /** The C++ {@code large_} workload builds a 10 MB stream. */
    private static final long LARGE_TARGET_BYTES = 10L * 1024 * 1024;

    @Param({"dom", "ondemand"})
    public String impl;

    /** {@code cellphones} = the small file; {@code large} = the 10 MB stream. */
    @Param({"cellphones", "large"})
    public String variant;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private WorkloadHarness.Reference<Map<String, Brand>> reference;

    /** The {@code brand} struct from {@code amazon_cellphones/amazon_cellphones.h}. */
    public record Brand(double cumulativeRating, long reviewsCount) {
    }

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "dom");
        byte[] file = BenchmarkData.loadBytes(BenchmarkData.AMAZON_CELLPHONES_NDJSON);
        bytes = "large".equals(variant) ? JsonCorpus.repeatNdocuments(file, LARGE_TARGET_BYTES) : file;
        domParser = new DomParser(Math.max(bytes.length + 1024, 1 << 20));
        onDemandParser = new OnDemandParser(Math.max(bytes.length + 1024, 1 << 20));
        reference = WorkloadHarness.reference(this::runDom);
        if ("ondemand".equals(impl)) {
            reference.validate(runOnDemand(), DiffFlags.NONE);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    @Benchmark
    public Map<String, Brand> run(Blackhole bh) {
        Map<String, Brand> result = "ondemand".equals(impl) ? runOnDemand() : runDom();
        bh.consume(result.size());
        return result;
    }

    /** Reference, port of {@code (large_)amazon_cellphones/simdjson_dom.h}. */
    public Map<String, Brand> runDom() {
        Map<String, Brand> result = new LinkedHashMap<>();
        try (DomDocumentStream stream = domParser.parseMany(bytes)) {
            boolean header = true;
            for (DomElement doc : stream) {
                if (header) { // Skip the header row.
                    header = false;
                    continue;
                }
                DomElement record = doc;
                accumulate(result,
                        record.at(1).getString(),
                        record.at(5).getDouble(),
                        record.at(7).getUint64());
            }
            WorkloadHarness.checkStreamError(stream.error(), "runDom");
        }
        return result;
    }

    /** Implementation under test, port of {@code (large_)amazon_cellphones/simdjson_ondemand.h}. */
    public Map<String, Brand> runOnDemand() {
        Map<String, Brand> result = new LinkedHashMap<>();
        OnDemandDocumentStream stream = onDemandParser.iterateMany(bytes);
        boolean header = true;
        for (OnDemandDocument doc : stream) {
            if (header) {
                header = false;
                continue;
            }
            // Both on-demand variants iterate the record array and switch on the position.
            String brand = null;
            double rating = 0;
            long reviews = 0;
            long index = 0;
            OnDemandArray record = doc.getArray();
            for (OnDemandValue value : record) {
                switch ((int) index) {
                    case 1 -> brand = value.getString();
                    case 5 -> rating = value.getDouble();
                    case 7 -> reviews = value.getUint64();
                    default -> {
                        // Unread values are skipped by the array iterator on the next step.
                    }
                }
                index++;
            }
            accumulate(result, brand, rating, reviews);
        }
        WorkloadHarness.checkStreamError(stream.error(), "runOnDemand");
        return result;
    }

    private static void accumulate(Map<String, Brand> result, String brand, double rating, long reviews) {
        Brand existing = result.get(brand);
        if (existing == null) {
            result.put(brand, new Brand(rating * reviews, reviews));
        } else {
            result.put(brand, new Brand(existing.cumulativeRating() + rating * reviews,
                    existing.reviewsCount() + reviews));
        }
    }
}