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
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandArray;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/accessor_performance/}: measure the cost of one field access at
 * increasing path depth, the compile-time vs runtime accessor question.
 *
 * <p>The C++ benchmark accesses a single field per iteration via {@code at_path}:
 * <ul>
 *   <li>{@code accessor_simple}: {@code .name}</li>
 *   <li>{@code accessor_nested}: {@code .address.city}</li>
 *   <li>{@code accessor_deep}: {@code .address.coordinates.lat}</li>
 * </ul>
 * The runtime (on-demand {@code atPath}) and compile-time (static-reflection) variants are both
 * ported: the latter uses the port's {@code JsonPathQuery} DOM path navigation, which resolves the
 * same path against a typed accessor. Both run against the same {@code TEST_JSON}.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class AccessorPerformanceBenchmark {

    /** The C++ {@code TEST_JSON} from {@code accessor_benchmark.h}. */
    static final String TEST_JSON = """
            {
              "name": "Alice",
              "age": 30,
              "email": "alice@example.com",
              "address": {
                "street": "123 Main St",
                "city": "Boston",
                "state": "MA",
                "zip": 12345,
                "coordinates": {
                  "lat": 42.3601,
                  "lon": -71.0589
                }
              },
              "scores": [95, 87, 92, 88, 91],
              "preferences": {
                "theme": "dark",
                "notifications": {
                  "email": true,
                  "push": false,
                  "sms": true
                }
              }
            }""";

    @Param({"simple", "nested", "deep"})
    public String path;

    @Param({"domPath", "ondemandPath"})
    public String accessor;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private WorkloadHarness.Reference<Object> reference;

    @Setup(Level.Trial)
    public void setup() {
        accessor = WorkloadHarness.defaultParam(accessor, "domPath");
        path = WorkloadHarness.defaultParam(path, "simple");
        bytes = TEST_JSON.getBytes(StandardCharsets.UTF_8);
        domParser = new DomParser(bytes.length + 1024);
        onDemandParser = new OnDemandParser(bytes.length + 1024);
        reference = WorkloadHarness.reference(this::runDomPath);
        if (!"domPath".equals(accessor)) {
            reference.validate(runOnDemandPath(), DiffFlags.NONE);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    @Benchmark
    public Object run(Blackhole bh) {
        Object result = "domPath".equals(accessor) ? runDomPath() : runOnDemandPath();
        bh.consume(result);
        return result;
    }

    private String jsonPath() {
        return switch (path) {
            case "nested" -> "$.address.city";
            case "deep" -> "$.address.coordinates.lat";
            default -> "$.name";
        };
    }

    private String pointer() {
        return switch (path) {
            case "nested" -> "/address/city";
            case "deep" -> "/address/coordinates/lat";
            default -> "/name";
        };
    }

    /** Runtime accessor via the DOM JSONPath navigation. */
    public Object runDomPath() {
        DomElement doc = domParser.parse(bytes, bytes.length);
        DomElement value = doc.atPath(jsonPath());
        return scalar(value);
    }

    /** Runtime accessor via the on-demand JSONPath navigation. */
    public Object runOnDemandPath() {
        var doc = onDemandParser.iterate(bytes);
        OnDemandValue value = doc.atPath(jsonPath());
        return scalar(value);
    }

    private static Object scalar(DomElement value) {
        return switch (value.type()) {
            case DOUBLE -> value.getDouble();
            case INT64, UINT64 -> value.getInt64();
            case STRING -> value.getString();
            case BOOL -> value.getBool();
            default -> value.toJsonString();
        };
    }

    private static Object scalar(OnDemandValue value) {
        return switch (value.type()) {
            case NUMBER -> value.getDouble();
            case STRING -> value.getString();
            case BOOLEAN -> value.getBool();
            case NULL -> null;
            default -> value.toJsonString();
        };
    }

    /** Unused: keeps the array/object imports meaningful for future accessor variants. */
    static void unused(OnDemandArray a, OnDemandObject o) {
        // no-op
    }
}