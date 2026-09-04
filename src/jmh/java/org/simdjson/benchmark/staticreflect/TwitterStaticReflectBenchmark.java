package org.simdjson.benchmark.staticreflect;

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
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.convert.JsonConverter;
import org.simdjson.convert.TypeReference;
import org.simdjson.ondemand.StdDeserializer;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/static_reflect/twitter_benchmark/} (issue #6): typed access to
 * {@code twitter.json} through the reflected (Java analogue of static-reflection) paths.
 *
 * <p>The C++ benchmark parses {@code twitter.json} into a reflected {@code TwitterData} struct
 * through {@code doc.get<T>()} (on-demand + reflection) and {@code simdjson::from<T>()}. The Java
 * analogues are {@link #onDemandTyped} (an {@link StdDeserializer} plan applied to an on-demand
 * value), {@link #convertTyped} ({@link JsonConverter#fromJson} owning its parser), and
 * {@link #typedList} (a {@link TypeReference} list, the closest analogue of the C++ array path).
 *
 * <p>All paths are cross-validated against an untyped DOM walk of the same document, mirroring the
 * C++ benchmark's {@code CHECK} against the reference structures.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class TwitterStaticReflectBenchmark {

    /** Simplified Twitter structures, matching {@code twitter_benchmark/twitter_data.h}. */
    public record User(long id, String name, String screen_name, String location, String description,
            boolean verified, long followers_count, long friends_count, long statuses_count) {
    }

    public record Status(String created_at, long id, String text, User user, long retweet_count,
            long favorite_count) {
    }

    public record TwitterData(List<Status> statuses) {
    }

    private byte[] bytes;
    private String json;
    
    @Setup(Level.Trial)
    public void setup() {
        bytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        json = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        // Reference: an independent untyped DOM walk building the same typed value. Validating the
        // typed paths against it (rather than against themselves) makes the check meaningful.
        WorkloadHarness.Reference<TwitterData> reference = WorkloadHarness.reference(this::reference);
        // Validate every typed path against the independent DOM walk, not just the first one.
        reference.validate(runConvertTyped(), DiffFlags.NONE);
        reference.validate(runOnDemandTyped(), DiffFlags.NONE);
        WorkloadHarness.Reference<List<Status>> statuses =
                WorkloadHarness.reference(() -> reference.get().statuses());
        statuses.validate(runTypedList(), DiffFlags.NONE);
    }

    /** Build the expected value by walking the DOM, independent of the reflected plan. */
    private TwitterData reference() {
        try (org.simdjson.dom.DomParser dom = new org.simdjson.dom.DomParser(bytes.length + 1024)) {
            org.simdjson.dom.DomArray statuses = dom.parse(bytes).atKey("statuses").getArray();
            List<Status> out = new java.util.ArrayList<>(statuses.size());
            for (org.simdjson.dom.DomElement s : statuses) {
                org.simdjson.dom.DomElement u = s.atKey("user");
                User user = new User(u.atKey("id").getInt64(), u.atKey("name").getString(),
                        u.atKey("screen_name").getString(), u.atKey("location").getString(),
                        u.atKey("description").getString(), u.atKey("verified").getBool(),
                        u.atKey("followers_count").getInt64(), u.atKey("friends_count").getInt64(),
                        u.atKey("statuses_count").getInt64());
                out.add(new Status(s.atKey("created_at").getString(), s.atKey("id").getInt64(),
                        s.atKey("text").getString(), user, s.atKey("retweet_count").getInt64(),
                        s.atKey("favorite_count").getInt64()));
            }
            return new TwitterData(out);
        }
    }

    private TwitterData runConvertTyped() {
        return JsonConverter.fromJson(json, TwitterData.class);
    }

    @Benchmark
    public TwitterData convertTyped(Blackhole bh) {
        TwitterData data = runConvertTyped();
        bh.consume(data);
        return data;
    }

    private TwitterData runOnDemandTyped() {
        try (org.simdjson.ondemand.OnDemandParser parser =
                new org.simdjson.ondemand.OnDemandParser(bytes.length + 1024)) {
            return parser.iterate(bytes).deserialize(StdDeserializer.forClass(TwitterData.class));
        }
    }

    private List<Status> runTypedList() {
        // A typed-array path: read just the statuses as a generic list.
        record Statuses(List<Status> statuses) {
        }
        return JsonConverter.fromJson(json, new TypeReference<Statuses>() {
        }).statuses();
    }

    @Benchmark
    public TwitterData onDemandTyped(Blackhole bh) {
        TwitterData data = runOnDemandTyped();
        bh.consume(data);
        return data;
    }

    @Benchmark
    public List<Status> typedList(Blackhole bh) {
        List<Status> statuses = runTypedList();
        bh.consume(statuses);
        return statuses;
    }
}