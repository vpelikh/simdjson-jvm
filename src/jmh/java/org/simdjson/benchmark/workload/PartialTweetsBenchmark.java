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
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.FieldConsumer;
import org.simdjson.ondemand.KeySelector;
import org.simdjson.ondemand.OnDemandArray;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/partial_tweets/}: extract a subset of tweet fields (id, text, author,
 * counts) into a batch of structs, the classic "partial deserialization" workload.
 *
 * <p>Three implementations, mirroring the C++ files:
 * <ul>
 *   <li>{@code dom} — reference, {@code partial_tweets/simdjson_dom.h};</li>
 *   <li>{@code ondemand} — {@code partial_tweets/simdjson_ondemand.h}, field-by-field {@code
 *       find_field};</li>
 *   <li>{@code keySelector} — {@code partial_tweets/simdjson_ondemand_key_selector.h}, the
 *       {@link KeySelector}/{@link OnDemandObject#forEach} batching path.</li>
 * </ul>
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class PartialTweetsBenchmark {

    @Param({"dom", "ondemand", "keySelector"})
    public String impl;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private WorkloadHarness.Reference<List<Tweet>> reference;
    private KeySelector tweetSelector;
    private KeySelector userSelector;

    /** The {@code tweet} / {@code twitter_user} structs from {@code partial_tweets/tweet.h}. */
    public record TwitterUser(long id, String screenName) {
    }

    public record Tweet(String createdAt, long id, String text, long inReplyToStatusId,
                        TwitterUser user, long retweetCount, long favoriteCount) {
    }

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "dom");
        bytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        domParser = new DomParser(bytes.length + 1024);
        onDemandParser = new OnDemandParser(bytes.length + 1024);
        reference = WorkloadHarness.reference(this::runDom);
        tweetSelector = KeySelector.of("created_at", "id", "text", "in_reply_to_status_id",
                "user", "retweet_count", "favorite_count");
        userSelector = KeySelector.of("id", "screen_name");
        if (!"dom".equals(impl)) {
            reference.validate(compute(), DiffFlags.NONE);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    @Benchmark
    public List<Tweet> run(Blackhole bh) {
        List<Tweet> result = compute();
        bh.consume(result.size());
        return result;
    }

    private List<Tweet> compute() {
        return switch (impl) {
            case "ondemand" -> runOnDemand();
            case "keySelector" -> runOnDemandKeySelector();
            default -> runDom();
        };
    }

    /** Reference: {@code partial_tweets/simdjson_dom.h}. */
    public List<Tweet> runDom() {
        List<Tweet> result = new ArrayList<>(100);
        DomElement doc = domParser.parse(bytes, bytes.length);
        for (DomElement tweet : doc.getObject().atKey("statuses").getArray()) {
            DomObject obj = tweet.getObject();
            DomElement user = obj.atKey("user");
            DomElement reply = obj.atKey("in_reply_to_status_id");
            result.add(new Tweet(
                    obj.atKey("created_at").getString(),
                    obj.atKey("id").getUint64(),
                    obj.atKey("text").getString(),
                    reply.isNull() ? 0 : reply.getUint64(),
                    new TwitterUser(
                            user.getObject().atKey("id").getUint64(),
                            user.getObject().atKey("screen_name").getString()),
                    obj.atKey("retweet_count").getUint64(),
                    obj.atKey("favorite_count").getUint64()));
        }
        return result;
    }

    /** {@code partial_tweets/simdjson_ondemand.h}. */
    public List<Tweet> runOnDemand() {
        List<Tweet> result = new ArrayList<>(100);
        var doc = onDemandParser.iterate(bytes);
        OnDemandArray statuses = doc.findField("statuses").getArray();
        for (OnDemandValue tweetValue : statuses) {
            OnDemandObject tweet = tweetValue.getObject();
            String createdAt = tweet.findField("created_at").getString();
            long id = tweet.findField("id").getUint64();
            String text = tweet.findField("text").getString();
            long reply = nullableInt(tweet.findField("in_reply_to_status_id"));
            OnDemandObject user = tweet.findField("user").getObject();
            TwitterUser twitterUser = new TwitterUser(
                    user.findField("id").getUint64(),
                    user.findField("screen_name").getString());
            long retweetCount = tweet.findField("retweet_count").getUint64();
            long favoriteCount = tweet.findField("favorite_count").getUint64();
            result.add(new Tweet(createdAt, id, text, reply, twitterUser, retweetCount, favoriteCount));
        }
        return result;
    }

    /** {@code partial_tweets/simdjson_ondemand_key_selector.h}. */
    public List<Tweet> runOnDemandKeySelector() {
        List<Tweet> result = new ArrayList<>(100);
        var doc = onDemandParser.iterate(bytes);
        OnDemandArray statuses = doc.findField("statuses").getArray();
        for (OnDemandValue tweetValue : statuses) {
            OnDemandObject tweet = tweetValue.getObject();
            // One pass over the object, binding the matched fields by selector index.
            TweetScratch scratch = new TweetScratch();
            FieldConsumer consumer = (index, value) -> {
                switch (index) {
                    case 0 -> scratch.createdAt = value.getString();
                    case 1 -> scratch.id = value.getUint64();
                    case 2 -> scratch.text = value.getString();
                    case 3 -> scratch.inReplyToStatusId = nullableInt(value);
                    case 4 -> {
                        OnDemandObject user = value.getObject();
                        TwitterUserScratch u = new TwitterUserScratch();
                        user.forEach(userSelector, (ui, uv) -> {
                            switch (ui) {
                                case 0 -> u.id = uv.getUint64();
                                case 1 -> u.screenName = uv.getString();
                                default -> {
                                }
                            }
                            return ErrorCode.SUCCESS;
                        });
                        scratch.user = new TwitterUser(u.id, u.screenName);
                    }
                    case 5 -> scratch.retweetCount = value.getUint64();
                    case 6 -> scratch.favoriteCount = value.getUint64();
                    default -> {
                    }
                }
                return ErrorCode.SUCCESS;
            };
            ErrorCode err = tweet.forEach(tweetSelector, consumer);
            if (err != ErrorCode.SUCCESS) {
                throw new IllegalStateException("forEach failed: " + err);
            }
            result.add(new Tweet(scratch.createdAt, scratch.id, scratch.text,
                    scratch.inReplyToStatusId, scratch.user,
                    scratch.retweetCount, scratch.favoriteCount));
        }
        return result;
    }

    /** Port of the C++ {@code nullable_int} helper. */
    private static long nullableInt(OnDemandValue value) {
        return value.isNull() ? 0 : value.getUint64();
    }

    private static final class TweetScratch {
        String createdAt;
        long id;
        String text;
        long inReplyToStatusId;
        TwitterUser user;
        long retweetCount;
        long favoriteCount;
    }

    private static final class TwitterUserScratch {
        long id;
        String screenName;
    }
}