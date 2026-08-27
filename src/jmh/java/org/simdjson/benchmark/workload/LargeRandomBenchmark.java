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
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;
import org.simdjson.benchmark.harness.JsonCorpus;
import org.simdjson.benchmark.harness.Point;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandArray;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/large_random/} and {@code benchmark/largerandom/}: extract every
 * {@code {x,y,z}} point from a very large array.
 *
 * <p>{@code large_random} uses {@code json_benchmark/string_runner} with a generated 1 000 000
 * element array ({@code large_random/simdjson_dom.h} reference, {@code large_random/simdjson_ondemand.h}
 * under test). {@code largerandom} is the same shape with the informal runner trio; only the
 * on-demand public-API variant ({@code largerandom/ondemand.h}) is ported — {@code iter.h} needs
 * the raw {@code json_iterator} ({@code iterate_raw}) and {@code sax.h} needs the SAX callbacks,
 * neither of which is part of the ported public API yet.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class LargeRandomBenchmark {

    /** The C++ {@code build_json_array(1000000)}. */
    @Param({"1000000"})
    public int count;

    @Param({"dom", "ondemand"})
    public String impl;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private WorkloadHarness.Reference<List<Point>> reference;

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "dom");
        bytes = JsonCorpus.largeRandom(count);
        domParser = new DomParser(bytes.length + 1024);
        onDemandParser = new OnDemandParser(bytes.length + 1024);
        reference = WorkloadHarness.reference(this::runDom);
        if ("ondemand".equals(impl)) {
            reference.validate(runOnDemand(), DiffFlags.IMPRECISE_FLOATS);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    @Benchmark
    public List<Point> run(Blackhole bh) {
        List<Point> result = "dom".equals(impl) ? runDom() : runOnDemand();
        bh.consume(result.size());
        return result;
    }

    /** Reference: {@code large_random/simdjson_dom.h} / {@code largerandom} DOM path. */
    public List<Point> runDom() {
        List<Point> result = new ArrayList<>(count);
        DomElement doc = domParser.parse(bytes, bytes.length);
        for (DomElement point : doc.getArray()) {
            result.add(new Point(
                    point.getObject().atKey("x").getDouble(),
                    point.getObject().atKey("y").getDouble(),
                    point.getObject().atKey("z").getDouble()));
        }
        return result;
    }

    /** {@code large_random/simdjson_ondemand.h} / {@code largerandom/ondemand.h}. */
    public List<Point> runOnDemand() {
        List<Point> result = new ArrayList<>(count);
        var doc = onDemandParser.iterate(bytes);
        OnDemandArray array = doc.getArray();
        for (OnDemandValue value : array) {
            OnDemandObject point = value.getObject();
            result.add(new Point(
                    point.findField("x").getDouble(),
                    point.findField("y").getDouble(),
                    point.findField("z").getDouble()));
        }
        return result;
    }
}