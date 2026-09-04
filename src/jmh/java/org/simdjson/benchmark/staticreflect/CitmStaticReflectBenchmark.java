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
import org.simdjson.ondemand.StdDeserializer;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/static_reflect/citm_catalog_benchmark/} (issue #6): typed access to
 * {@code citm_catalog.json} through the reflected paths.
 *
 * <p>The C++ benchmark parses the catalog into reflected structs via {@code doc.get<T>()} and
 * {@code simdjson::from<T>()}. The Java analogues are {@link #onDemandTyped} (a reflected plan on an
 * on-demand value) and {@link #convertTyped} ({@link JsonConverter#fromJson}). The catalog's
 * top-level maps ({@code areaNames}, {@code events}, ...) exercise the reflected {@code Map} and
 * nested-record paths.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class CitmStaticReflectBenchmark {

    /** Simplified event, matching the projection used by the C++ reflected struct. */
    public record Event(long id, String name, List<Long> subTopicIds, List<Long> topicIds) {
    }

    /** One performance's minimal projection, mirroring the C++ reflected struct fields. */
    public record Performance(long eventId, long id, Optional<String> logo, Optional<String> name,
            long start, String venueCode) {
    }

    /** The top-level catalog: string maps plus the event and performance maps. */
    public record CitmCatalog(
            Map<String, String> areaNames,
            Map<String, Event> events,
            List<Performance> performances) {
    }

    private byte[] bytes;
    private String json;

    @Setup(Level.Trial)
    public void setup() {
        bytes = BenchmarkData.loadBytes(BenchmarkData.CITM_CATALOG_JSON);
        json = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        // Validate the typed paths against an independent untyped DOM walk.
        WorkloadHarness.Reference<CitmCatalog> reference =
                WorkloadHarness.reference(this::reference);
        // Validate every typed path against the independent DOM walk, not just the first one.
        reference.validate(runConvertTyped(), DiffFlags.NONE);
        reference.validate(runOnDemandTyped(), DiffFlags.NONE);
    }

    /** Build the expected value by walking the DOM, independent of the reflected plan. */
    private CitmCatalog reference() {
        try (org.simdjson.dom.DomParser dom = new org.simdjson.dom.DomParser(bytes.length + 1024)) {
            org.simdjson.dom.DomElement root = dom.parse(bytes);
            Map<String, String> areaNames = new java.util.LinkedHashMap<>();
            for (org.simdjson.dom.KeyValuePair kv : root.atKey("areaNames").getObject()) {
                areaNames.put(kv.key(), kv.value().getString());
            }
            Map<String, Event> events = new java.util.LinkedHashMap<>();
            for (org.simdjson.dom.KeyValuePair kv : root.atKey("events").getObject()) {
                org.simdjson.dom.DomElement v = kv.value();
                events.put(kv.key(), new Event(v.atKey("id").getInt64(), v.atKey("name").getString(),
                        readLongs(v.atKey("subTopicIds")), readLongs(v.atKey("topicIds"))));
            }
            List<Performance> performances = new java.util.ArrayList<>();
            for (org.simdjson.dom.DomElement p : root.atKey("performances").getArray()) {
                performances.add(new Performance(p.atKey("eventId").getInt64(),
                        p.atKey("id").getInt64(), optional(p.atKey("logo")),
                        optional(p.atKey("name")), p.atKey("start").getInt64(),
                        p.atKey("venueCode").getString()));
            }
            return new CitmCatalog(areaNames, events, performances);
        }
    }

    private static List<Long> readLongs(org.simdjson.dom.DomElement array) {
        List<Long> out = new java.util.ArrayList<>(array.getArray().size());
        for (org.simdjson.dom.DomElement e : array.getArray()) {
            out.add(e.getInt64());
        }
        return out;
    }

    private static Optional<String> optional(org.simdjson.dom.DomElement element) {
        return element.isNull() ? Optional.empty() : Optional.of(element.getString());
    }

    private CitmCatalog runConvertTyped() {
        return JsonConverter.fromJson(json, CitmCatalog.class);
    }

    @Benchmark
    public CitmCatalog convertTyped(Blackhole bh) {
        CitmCatalog c = runConvertTyped();
        bh.consume(c);
        return c;
    }

    private CitmCatalog runOnDemandTyped() {
        try (org.simdjson.ondemand.OnDemandParser parser =
                new org.simdjson.ondemand.OnDemandParser(bytes.length + 1024)) {
            return parser.iterate(bytes).deserialize(StdDeserializer.forClass(CitmCatalog.class));
        }
    }

    @Benchmark
    public CitmCatalog onDemandTyped(Blackhole bh) {
        CitmCatalog c = runOnDemandTyped();
        bh.consume(c);
        return c;
    }
}