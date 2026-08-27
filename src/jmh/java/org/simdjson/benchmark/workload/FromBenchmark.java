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
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.convert.JsonConverter;
import org.simdjson.ondemand.Deserializer;
import org.simdjson.ondemand.OnDemandParser;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/from/}: deserialize a small car record and a large array of car records
 * into typed Java objects, comparing the classic on-demand path with the {@code from}-style
 * convenience entry point.
 *
 * <p>C++ {@code from_benchmark.cpp} benchmarks three paths on a tiny record
 * ({@code simdjson classic}, {@code simdjson::from<Car>() (no parser)},
 * {@code simdjson::from<Car>() (with parser)}) and then the same three on a one-million-element
 * array. In Java the analogues are {@link #classicTiny} / {@link #fromTiny} (the parser-reuse
 * distinction collapses because {@code JsonConverter.fromJson} owns its parser) and
 * {@link #classicArray} / {@link #fromArray}.
 *
 * <p>The C++ {@code Car} intentionally omits {@code tire_pressure} ({@code car_helpers.h}); the
 * Java {@code Car} record matches that field set so the deserialization work is comparable.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class FromBenchmark {

    /** Port of the C++ {@code Car} struct (make, model, year). */
    public record Car(String make, String model, long year) {
    }

    private static final String TINY_JSON =
            "{ \"make\": \"Toyota\", \"model\": \"Camry\",  \"year\": 2018, \"tire_pressure\": [ 40.1, 39.9 ] }";

    private static final int ARRAY_SIZE = 1_000_000;

    @Param({"tiny", "array"})
    public String workload;

    @Param({"classic", "from"})
    public String impl;

    private byte[] tinyBytes;
    private byte[] arrayBytes;
    private OnDemandParser parser;
    private Deserializer<Car> carDeserializer;
    private WorkloadHarness.Reference<Car> tinyReference;
    private WorkloadHarness.Reference<List<Car>> arrayReference;

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "classic");
        tinyBytes = TINY_JSON.getBytes(StandardCharsets.UTF_8);
        arrayBytes = generateCarArray(ARRAY_SIZE);
        parser = new OnDemandParser(Math.max(arrayBytes.length + 1024, 1 << 20));
        carDeserializer = JsonConverter.deserializerFor(Car.class);
        tinyReference = WorkloadHarness.reference(this::runClassicTiny);
        arrayReference = WorkloadHarness.reference(this::runClassicArray);
        if ("from".equals(impl)) {
            if ("tiny".equals(workload)) {
                tinyReference.validate(runFromTiny(), DiffFlags.NONE);
            } else {
                arrayReference.validate(runFromArray(), DiffFlags.NONE);
            }
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        parser.close();
    }

    @Benchmark
    public Object run(Blackhole bh) {
        Object result;
        if ("tiny".equals(workload)) {
            result = "classic".equals(impl) ? runClassicTiny() : runFromTiny();
        } else {
            result = "classic".equals(impl) ? runClassicArray() : runFromArray();
        }
        bh.consume(result);
        return result;
    }

    /** Classic on-demand: {@code doc.get<Car>()}. */
    public Car runClassicTiny() {
        var doc = parser.iterate(tinyBytes);
        return doc.deserialize(carDeserializer);
    }

    /** {@code simdjson::from(json)} equivalent: parse and convert in one call. */
    public Car runFromTiny() {
        return JsonConverter.fromJson(tinyBytes, Car.class);
    }

    /** Classic on-demand over a large array. */
    public List<Car> runClassicArray() {
        var doc = parser.iterate(arrayBytes);
        return doc.deserialize(arrayDeserializer());
    }

    /** {@code simdjson::from(json)} over a large array. */
    public List<Car> runFromArray() {
        return JsonConverter.fromJson(arrayBytes, new org.simdjson.convert.TypeReference<List<Car>>() {
        });
    }

    @SuppressWarnings("unchecked")
    private Deserializer<List<Car>> arrayDeserializer() {
        return (Deserializer<List<Car>>) (Deserializer<?>) JsonConverter.deserializerFor(
                new org.simdjson.convert.TypeReference<List<Car>>() {
                }.getType());
    }

    /** Port of {@code car_helpers.h generate_car_json_array}. */
    public static byte[] generateCarArray(int n) {
        String[] makes = {"Toyota", "Honda", "Ford", "BMW", "Mazda"};
        String[] models = {"Camry", "Civic", "Focus", "320i", "3"};
        java.util.Random rng = new java.util.Random(42);
        StringBuilder sb = new StringBuilder(n * 70);
        sb.append("[\n");
        for (int i = 0; i < n; i++) {
            sb.append("{ \"make\": \"").append(makes[rng.nextInt(makes.length)])
                    .append("\", \"model\": \"").append(models[rng.nextInt(models.length)])
                    .append("\",  \"year\": ").append(2000 + rng.nextInt(26))
                    .append(", \"tire_pressure\": [ ")
                    .append(String.format(java.util.Locale.ROOT, "%.1f", 30.0 + rng.nextDouble() * 15))
                    .append(", ")
                    .append(String.format(java.util.Locale.ROOT, "%.1f", 30.0 + rng.nextDouble() * 15))
                    .append(" ] }");
            if (i < n - 1) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append(']');
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }
}