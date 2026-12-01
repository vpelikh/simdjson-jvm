package org.simdjson.benchmark.thirdparty;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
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
import org.simdjson.benchmark.workload.TopTweetBenchmark;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * End-to-end typed workload, simdjson-jvm against Jackson: find the tweet with the highest
 * retweet count not exceeding a threshold in {@code twitter.json}, then read its text and author
 * screen name — the workload of {@code benchmark/top_tweet/} and of every
 * "parse my API response into objects" Jackson application.
 *
 * <p>{@link org.simdjson.benchmark.workload.TopTweetBenchmark} ports the C++ harness and compares
 * simdjson-jvm against <em>itself</em>; this class extends the comparison across libraries, timed
 * in one fork so the numbers are directly comparable:
 *
 * <ul>
 *   <li>{@code dom} — simdjson-jvm DOM navigation, the port of {@code top_tweet/simdjson_dom.h}.
 *       This is the reference result.</li>
 *   <li>{@code ondemand} — simdjson-jvm on-demand, port of {@code top_tweet/simdjson_ondemand.h}.</li>
 *   <li>{@code jackson_tree} — {@code ObjectMapper.readTree} plus {@code JsonNode} navigation:
 *       the shape most hand-written Jackson tweet parsers take.</li>
 *   <li>{@code jackson_pojo} — full data binding: {@code readValue} materialises the whole
 *       statuses list into Java records (explicit {@code @JsonProperty} bindings, unknown
 *       properties skipped),
 *       then the predicate runs on typed getters. This is the strongest arm you can field for
 *       Jackson — it measures Jackson's flagship use case, not its worst one — and it is exactly
 *       where simdjson's convert/on-demand typed paths compete.</li>
 * </ul>
 *
 * <p>All four implementations must produce the same
 * {@link TopTweetBenchmark.TopTweet}; the non-reference implementations are validated in
 * {@link #setup()} before anything is timed, so a fast-but-wrong arm fails the run instead of
 * reporting a bogus win.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class JacksonTopTweetBenchmark {

    /** C++ {@code top_tweet} runner passes {@code max_retweet_count = 60}. */
    static final long MAX_RETWEET_COUNT = 60;

    /** Implementation under measurement, see the class javadoc. */
    @Param({"dom", "ondemand", "jackson_tree", "jackson_pojo"})
    public String impl;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private ObjectMapper objectMapper;
    private WorkloadHarness.Reference<TopTweetBenchmark.TopTweet> reference;

    // ------------------------------------------------------------------
    // Jackson data-binding target types: only the bound fields are declared, mapped explicitly
    // (@JsonProperty), everything else ignored (@JsonIgnoreProperties). Works identically on
    // every Jackson major — no naming strategy or feature defaults relied upon.
    // ------------------------------------------------------------------

    /** The twitter.json root: we only bind the statuses list. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FeedPojo(List<TweetPojo> statuses) {
    }

    /** A status entry, restricted to the fields the workload reads. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TweetPojo(String text,
                            @JsonProperty("retweet_count") long retweetCount,
                            UserPojo user) {
    }

    /** A user object, restricted to the author handle. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UserPojo(@JsonProperty("screen_name") String screenName) {
    }

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "dom");
        bytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        domParser = new DomParser(bytes.length + 1024);
        onDemandParser = new OnDemandParser(bytes.length + 1024);
        // Jackson 3: shared, thread-safe mapper; the binding itself is explicit on the records.
        objectMapper = JsonMapper.builder().build();
        // Validate eagerly so an implementation that disagrees fails before any timing.
        // (Mirrors TopTweetBenchmark, which validates "ondemand"; the jackson arms opt in here.)
        if (!"dom".equals(impl)) {
            reference = WorkloadHarness.reference(this::runDom);
            reference.validate(run(), DiffFlags.NONE);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    @Benchmark
    public TopTweetBenchmark.TopTweet run(Blackhole bh) {
        TopTweetBenchmark.TopTweet result = run();
        bh.consume(result);
        return result;
    }

    /** Dispatch to the implementation named by {@link #impl}; used directly by the validation tests. */
    public TopTweetBenchmark.TopTweet run() {
        return switch (impl) {
            case "dom" -> runDom();
            case "ondemand" -> runOnDemand();
            case "jackson_tree" -> runJacksonTree();
            case "jackson_pojo" -> runJacksonPojo();
            default -> throw new IllegalArgumentException("unknown impl: " + impl);
        };
    }

    /** Reference implementation, a copy of {@code TopTweetBenchmark.runDom()}. */
    public TopTweetBenchmark.TopTweet runDom() {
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
            return new TopTweetBenchmark.TopTweet(-1, "", "");
        }
        String text = topTweet.getObject().atKey("text").getString();
        String screenName =
                topTweet.getObject().atKey("user").getObject().atKey("screen_name").getString();
        return new TopTweetBenchmark.TopTweet(retweetCount, screenName, text);
    }

    /** On-demand implementation, a copy of {@code TopTweetBenchmark.runOnDemand()}. */
    public TopTweetBenchmark.TopTweet runOnDemand() {
        long retweetCount = -1;
        String text = "";
        String screenName = "";
        OnDemandDocument doc = onDemandParser.iterate(bytes);
        Iterable<OnDemandValue> statuses = doc.findField("statuses").getArray();
        for (OnDemandValue tweetValue : statuses) {
            OnDemandObject tweet = tweetValue.getObject();
            // Read in document order so retrieval stays forward-only, as in C++.
            String tweetText = tweet.findField("text").getString();
            String tweetScreenName =
                    tweet.findField("user").getObject().findField("screen_name").getString();
            long count = tweet.findField("retweet_count").getInt64();
            if (count <= MAX_RETWEET_COUNT && count >= retweetCount) {
                retweetCount = count;
                text = tweetText;
                screenName = tweetScreenName;
            }
        }
        return new TopTweetBenchmark.TopTweet(retweetCount, screenName, text);
    }

    /** Jackson tree API: full {@code JsonNode} materialisation, then the same navigation. */
    public TopTweetBenchmark.TopTweet runJacksonTree() {
        JsonNode best = null;
        long retweetCount = -1;
        for (JsonNode tweet : readTree().path("statuses")) {
            long count = tweet.path("retweet_count").asLong(-1);
            if (count <= MAX_RETWEET_COUNT && count >= retweetCount) {
                retweetCount = count;
                best = tweet;
            }
        }
        if (best == null) {
            return new TopTweetBenchmark.TopTweet(-1, "", "");
        }
        String text = best.path("text").asText();
        String screenName = best.path("user").path("screen_name").asText();
        return new TopTweetBenchmark.TopTweet(retweetCount, screenName, text);
    }

    /** Jackson data binding: materialise every status into records, scan the typed getters. */
    public TopTweetBenchmark.TopTweet runJacksonPojo() {
        // Jackson 3: readValue surfaces malformed/unmappable input as unchecked JacksonException.
        FeedPojo feed = objectMapper.readValue(bytes, FeedPojo.class);
        TweetPojo best = null;
        long retweetCount = -1;
        for (TweetPojo tweet : feed.statuses()) {
            long count = tweet.retweetCount();
            if (count <= MAX_RETWEET_COUNT && count >= retweetCount) {
                retweetCount = count;
                best = tweet;
            }
        }
        if (best == null) {
            return new TopTweetBenchmark.TopTweet(-1, "", "");
        }
        return new TopTweetBenchmark.TopTweet(retweetCount, best.user().screenName(), best.text());
    }

    private JsonNode readTree() {
        return objectMapper.readTree(bytes);
    }
}
