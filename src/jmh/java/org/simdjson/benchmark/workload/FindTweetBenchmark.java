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
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandArray;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/find_tweet/}: locate the tweet with a specific id and return its text.
 *
 * <p>Reference: {@code find_tweet/simdjson_dom.h}; implementation under test:
 * {@code find_tweet/simdjson_ondemand.h}. The C++ runner uses the id {@code 505874901689851904}.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class FindTweetBenchmark {

    /** The id the C++ {@code find_tweet} runner searches for. */
    static final long FIND_ID = 505874901689851904L;

    @Param({"dom", "ondemand"})
    public String impl;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private WorkloadHarness.Reference<String> reference;

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "dom");
        bytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        domParser = new DomParser(bytes.length + 1024);
        onDemandParser = new OnDemandParser(bytes.length + 1024);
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
    public String run(Blackhole bh) {
        String text = "dom".equals(impl) ? runDom() : runOnDemand();
        bh.consume(text);
        return text;
    }

    /** Reference: {@code find_tweet/simdjson_dom.h}. */
    public String runDom() {
        DomElement doc = domParser.parse(bytes, bytes.length);
        for (DomElement tweet : doc.getObject().atKey("statuses").getArray()) {
            if (tweet.getObject().atKey("id").getUint64() == FIND_ID) {
                return tweet.getObject().atKey("text").getString();
            }
        }
        return "";
    }

    /** Implementation under test: {@code find_tweet/simdjson_ondemand.h}. */
    public String runOnDemand() {
        var doc = onDemandParser.iterate(bytes);
        OnDemandArray statuses = doc.findField("statuses").getArray();
        for (OnDemandValue tweetValue : statuses) {
            OnDemandObject tweet = tweetValue.getObject();
            if (tweet.findField("id").getUint64() == FIND_ID) {
                return tweet.findField("text").getString();
            }
        }
        return "";
    }
}