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
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandArray;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/distinct_user_id/}: collect every distinct user id referenced by the
 * twitter timeline, including the ids of retweeted-status authors.
 *
 * <p>Reference: {@code distinct_user_id/simdjson_dom.h}; implementation under test:
 * {@code distinct_user_id/simdjson_ondemand.h}. The C++ workload's JSON-pointer variants
 * ({@code *_json_pointer.h}) map to the {@code domPointer}/{@code ondemandPointer} parameters.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class DistinctUserIdBenchmark {

    @Param({"dom", "ondemand", "domPointer", "ondemandPointer"})
    public String impl;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private WorkloadHarness.Reference<int[]> reference;

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "dom");
        bytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        domParser = new DomParser(bytes.length + 1024);
        onDemandParser = new OnDemandParser(bytes.length + 1024);
        reference = WorkloadHarness.reference(() -> distinct(runDom()));
        if (!"dom".equals(impl)) {
            reference.validate(distinct(compute()), DiffFlags.NONE);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    @Benchmark
    public int run(Blackhole bh) {
        int[] ids = distinct(compute());
        bh.consume(ids.length);
        return ids.length;
    }

    private long[] compute() {
        return switch (impl) {
            case "ondemand" -> runOnDemand();
            case "domPointer" -> runDomPointer();
            case "ondemandPointer" -> runOnDemandPointer();
            default -> runDom();
        };
    }

    /** Sort-and-dedupe, matching the C++ {@code after_run}. */
    private static int[] distinct(long[] ids) {
        int[] sorted = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            // The C++ workload stores uint64 ids; twitter ids fit in 32 bits here.
            sorted[i] = (int) ids[i];
        }
        Arrays.sort(sorted);
        int unique = 0;
        for (int i = 0; i < sorted.length; i++) {
            if (i == 0 || sorted[i] != sorted[i - 1]) {
                sorted[unique++] = sorted[i];
            }
        }
        return Arrays.copyOf(sorted, unique);
    }

    /** Reference: {@code distinct_user_id/simdjson_dom.h}. */
    public long[] runDom() {
        LongBuffer out = new LongBuffer();
        DomElement doc = domParser.parse(bytes, bytes.length);
        for (DomElement tweet : doc.getObject().atKey("statuses").getArray()) {
            DomObject obj = tweet.getObject();
            out.add(obj.atKey("user").getObject().atKey("id").getUint64());
            DomElement retweet = tryAtKey(obj, "retweeted_status");
            if (retweet != null) {
                out.add(retweet.getObject().atKey("user").getObject().atKey("id").getUint64());
            }
        }
        return out.toArray();
    }

    /** {@code distinct_user_id/simdjson_ondemand.h}. */
    public long[] runOnDemand() {
        LongBuffer out = new LongBuffer();
        var doc = onDemandParser.iterate(bytes);
        OnDemandArray statuses = doc.findField("statuses").getArray();
        for (OnDemandValue tweetValue : statuses) {
            OnDemandObject tweet = tweetValue.getObject();
            out.add(tweet.findField("user").getObject().findField("id").getUint64());
            // Not all tweets have a "retweeted_status"; when they do, collect the author id.
            OnDemandValue retweet = tryFindField(tweet, "retweeted_status");
            if (retweet == null) {
                continue;
            }
            out.add(retweet.getObject().findField("user").getObject().findField("id").getUint64());
        }
        return out.toArray();
    }

    /** {@code distinct_user_id/simdjson_dom_json_pointer.h}. */
    public long[] runDomPointer() {
        LongBuffer out = new LongBuffer();
        DomElement doc = domParser.parse(bytes, bytes.length);
        for (DomElement tweet : doc.getObject().atKey("statuses").getArray()) {
            out.add(tweet.atPointer("/user/id").getUint64());
            DomElement retweetId = tryAtPointer(tweet, "/retweeted_status/user/id");
            if (retweetId != null) {
                out.add(retweetId.getUint64());
            }
        }
        return out.toArray();
    }

    /** {@code distinct_user_id/simdjson_ondemand_json_pointer.h}. */
    public long[] runOnDemandPointer() {
        LongBuffer out = new LongBuffer();
        var doc = onDemandParser.iterate(bytes);
        OnDemandArray statuses = doc.findField("statuses").getArray();
        for (OnDemandValue tweetValue : statuses) {
            // Resolve the tweet object once, then navigate it by JSON pointer (matching the C++
            // `tweet.at_pointer(...)` calls on an ondemand::object, which rewinds per call).
            OnDemandObject tweet = tweetValue.getObject();
            out.add(tweet.atPointer("/user/id").getUint64());
            try {
                out.add(tweet.atPointer("/retweeted_status/user/id").getUint64());
            } catch (SimdjsonError e) {
                if (e.error() != ErrorCode.NO_SUCH_FIELD) {
                    throw e;
                }
            }
        }
        return out.toArray();
    }

    private static DomElement tryAtKey(DomObject obj, String key) {
        try {
            return obj.atKey(key);
        } catch (SimdjsonError e) {
            if (e.error() == ErrorCode.NO_SUCH_FIELD) {
                return null;
            }
            throw e;
        }
    }

    private static OnDemandValue tryFindField(OnDemandObject obj, String key) {
        try {
            return obj.findField(key);
        } catch (SimdjsonError e) {
            if (e.error() == ErrorCode.NO_SUCH_FIELD) {
                return null;
            }
            throw e;
        }
    }

    private static DomElement tryAtPointer(DomElement element, String pointer) {
        try {
            return element.atPointer(pointer);
        } catch (SimdjsonError e) {
            if (e.error() == ErrorCode.NO_SUCH_FIELD) {
                return null;
            }
            throw e;
        }
    }

    /** A growable long collector (the Java equivalent of the C++ {@code std::vector<uint64_t>}). */
    private static final class LongBuffer {
        private long[] data = new long[512];
        private int size;

        void add(long value) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = value;
        }

        long[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }
}