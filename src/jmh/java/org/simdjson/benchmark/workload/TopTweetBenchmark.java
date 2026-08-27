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
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/top_tweet/}: find the tweet with the highest retweet count not exceeding
 * a threshold, then read its text and author screen name.
 *
 * <p>Reference: {@code top_tweet/simdjson_dom.h}; implementation under test:
 * {@code top_tweet/simdjson_ondemand.h}. The C++ harness runs both and diffs the result, which the
 * {@code @Setup} validation here does too.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class TopTweetBenchmark {

    /** C++ {@code top_tweet} runner passes {@code max_retweet_count = 60}. */
    static final long MAX_RETWEET_COUNT = 60;

    /** Which API to benchmark. */
    @Param({"dom", "ondemand"})
    public String impl;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private WorkloadHarness.Reference<TopTweet> reference;

    /** The {@code top_tweet_result} struct from {@code top_tweet/top_tweet.h}. */
    public record TopTweet(long retweetCount, String screenName, String text) {
    }

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "dom");
        bytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        domParser = new DomParser(bytes.length + 1024);
        onDemandParser = new OnDemandParser(bytes.length + 1024);
        reference = WorkloadHarness.reference(this::runDom);
        // Validate eagerly so a mismatch fails the run before any timing.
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
    public TopTweet run(Blackhole bh) {
        TopTweet result = "dom".equals(impl) ? runDom() : runOnDemand();
        bh.consume(result);
        return result;
    }

    /** Reference implementation, port of {@code top_tweet/simdjson_dom.h}. */
    public TopTweet runDom() {
        long retweetCount = -1;
        DomElement topTweet = null;
        DomElement doc = domParser.parse(bytes, bytes.length);
        for (DomElement tweet : doc.getObject().atKey("statuses").getArray()) {
            long count = tweet.getObject().atKey("retweet_count").getInt64();
            if (count <= MAX_RETWEET_COUNT && count >= retweetCount) {
                retweetCount = count;
                topTweet = tweet;
            }
        }
        if (topTweet == null) {
            return new TopTweet(-1, "", "");
        }
        String text = topTweet.getObject().atKey("text").getString();
        String screenName = topTweet.getObject().atKey("user").getObject().atKey("screen_name").getString();
        return new TopTweet(retweetCount, screenName, text);
    }

    /** Implementation under test, port of {@code top_tweet/simdjson_ondemand.h}. */
    public TopTweet runOnDemand() {
        long retweetCount = -1;
        String text = "";
        String screenName = "";
        OnDemandDocument doc = onDemandParser.iterate(bytes);
        // C++ iterates an ondemand::object over the "statuses" array; the Java port exposes the
        // array explicitly and each element is cast to an object.
        Iterable<OnDemandValue> statuses = doc.findField("statuses").getArray();
        for (OnDemandValue tweetValue : statuses) {
            OnDemandObject tweet = tweetValue.getObject();
            // text, user.screen_name and retweet_count generally appear in document order, so
            // reading them in that order lets on-demand retrieval stay forward-only (the C++
            // implementation relies on the same ordering).
            String tweetText = tweet.findField("text").getString();
            String tweetScreenName = tweet.findField("user").getObject().findField("screen_name").getString();
            long count = tweet.findField("retweet_count").getInt64();
            if (count <= MAX_RETWEET_COUNT && count >= retweetCount) {
                retweetCount = count;
                text = tweetText;
                screenName = tweetScreenName;
            }
        }
        return new TopTweet(retweetCount, screenName, text);
    }
}