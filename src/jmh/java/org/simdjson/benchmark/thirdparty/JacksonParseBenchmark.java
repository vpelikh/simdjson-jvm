package org.simdjson.benchmark.thirdparty;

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
import org.simdjson.PaddedInput;
import org.simdjson.PaddedStringView;
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.JsonType;
import org.simdjson.ondemand.OnDemandField;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.TimeUnit;

/**
 * Full-document parse throughput: simdjson-jvm against Jackson.
 *
 * <p>The Java counterpart of the C++ third-party comparison harnesses
 * ({@code benchmark/nlohmann_json*, benchmark/rapidjson*}): one corpus file, parsed end to end by
 * each library, timed in the same fork so the numbers are directly comparable. Unlike the C++ tree
 * those harnesses are reference-only, this one runs in CI: an implementation cannot win by being
 * fast and wrong — every non-reference implementation is validated against the simdjson DOM scalar
 * count in {@link #setup()} before anything is timed (port of {@code diff_results}).
 *
 * <p>All four implementations compute the same quantity: the number of JSON scalar values
 * (strings, numbers, booleans, nulls) in the document. Containers and member names are not
 * counted, so the result depends only on parsing, not on any library-specific materialisation.
 *
 * <ul>
 *   <li>{@code simdjson_dom} — stage 1 + stage 2 build the tape, then a DOM walk counts leaves.
 *       This is the reference result. The caller owns the padding, mirroring the C++
 *       {@code parse.cpp} measurement over a reusable {@code padded_string}; the buffer copy
 *       cost is attributed to neither library.</li>
 *   <li>{@code simdjson_ondemand} — lazy depth-first descent over the structural indexes; no
 *       element tree is built. Like the DOM arm, it iterates a padded buffer prepared once in
 *       {@link #setup()}.</li>
 *   <li>{@code jackson_tree} — {@code ObjectMapper.readTree}: builds the full {@code JsonNode}
 *       tree, then walks it. Jackson's closest analogue to the DOM API.</li>
 *   <li>{@code jackson_stream} — {@code JsonParser.nextToken()} over the whole document, counting
 *       value tokens. Jackson streaming allocates far less than the tree API, but still decodes
 *       and validates every token into a reader-side representation.</li>
 * </ul>
 *
 * <p>Caveats when reading these numbers: every arm measures "parse + typed traversal through
 * each library's idiomatic read API", so per-element materialisation is charged where the API
 * does it lazily (simdjson-jvm DOM wrapper views) but amortised into parsing where it happens
 * eagerly (Jackson's pre-built {@code JsonNode} graph). The companion
 * {@code jackson_stream} arm counts tokens only — Jackson decodes string/number payloads
 * lazily, so it acts as a structural-scan upper bound rather than an equal-work decode. For
 * the traversal-free comparison of the raw pipelines see {@link JacksonMaterializeBenchmark}.
 *
 * <p>Throughput is operations per second where one operation parses a whole file; divide by the
 * file size for MB/s. Jackson 3 ({@code tools.jackson.core:jackson-databind}) is pinned in
 * {@code build.gradle.kts} and appears only on the benchmark classpath — the library itself never
 * depends on it.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class JacksonParseBenchmark {

    /** simdjson's overshoot padding; kept local so the JMH source set needs no internals. */
    static final int PADDING = 64;

    /** Parser under measurement, see the class javadoc. */
    @Param({"simdjson_dom", "simdjson_ondemand", "jackson_tree", "jackson_stream"})
    public String impl;

    /** Which corpus file to parse. */
    @Param({"twitter.json", "citm_catalog.json", "gsoc-2018.json", "numbers.json"})
    public String file;

    private byte[] bytes;
    private byte[] paddedBytes;
    /** Borrowed, zero-copy padded view over {@link #paddedBytes} for the on-demand arm. */
    private PaddedInput paddedInput;
    private PaddedStringView paddedView;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private ObjectMapper objectMapper;
    private WorkloadHarness.Reference<Long> reference;

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "simdjson_dom");
        bytes = BenchmarkData.loadBytes(file);
        paddedBytes = new byte[bytes.length + PADDING];
        System.arraycopy(bytes, 0, paddedBytes, 0, bytes.length);
        // Spare == SIMDJSON_PADDING, so this borrows paddedBytes instead of copying.
        paddedInput = PaddedInput.of(paddedBytes, bytes.length);
        paddedView = paddedInput.asView();
        domParser = new DomParser(Math.max(bytes.length + PADDING, 1 << 20));
        onDemandParser = new OnDemandParser(bytes.length + 1024);
        // Jackson 3: shared, thread-safe mapper; parsers/generators are created per operation.
        objectMapper = JsonMapper.builder().build();
        if (!"simdjson_dom".equals(impl)) {
            // Validate eagerly so an implementation that disagrees fails before any timing.
            reference = WorkloadHarness.reference(this::countSimdjsonDom);
            reference.validate(runImpl(), DiffFlags.NONE);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
        paddedInput.close();
    }

    @Benchmark
    public long run(Blackhole bh) {
        long values = runImpl();
        bh.consume(values);
        return values;
    }

    private long runImpl() {
        return switch (impl) {
            case "simdjson_dom" -> countSimdjsonDom();
            case "simdjson_ondemand" -> countSimdjsonOnDemand();
            case "jackson_tree" -> countJacksonTree();
            case "jackson_stream" -> countJacksonStream();
            default -> throw new IllegalArgumentException("unknown impl: " + impl);
        };
    }

    /** Reference implementation: full tape construction (stage 1 + stage 2), then a DOM leaf walk. */
    public long countSimdjsonDom() {
        // Caller-owned padding, the equivalent of parsing a reused padded_string in C++: the
        // buffer copy stays outside the measured region, as it does for the Jackson parsers below.
        DomElement root = domParser.parse(paddedBytes, 0, bytes.length, false);
        return countDomLeaves(root);
    }

    private static long countDomLeaves(DomElement element) {
        switch (element.type()) {
            case ARRAY: {
                long sum = 0;
                for (DomElement child : element.getArray()) {
                    sum += countDomLeaves(child);
                }
                return sum;
            }
            case OBJECT: {
                long sum = 0;
                for (var entry : element.getObject()) {
                    sum += countDomLeaves(entry.value());
                }
                return sum;
            }
            default:
                return 1; // a scalar: string, number, bool, null or bigint
        }
    }

    /** Lazy counterpart: depth-first descent over the structural indexes, no element tree built. */
    public long countSimdjsonOnDemand() {
        return countOnDemandLeaves(onDemandParser.iterate(paddedView).getValue());
    }

    private static long countOnDemandLeaves(OnDemandValue value) {
        JsonType type = value.type();
        if (type == JsonType.ARRAY) {
            long sum = 0;
            for (OnDemandValue child : value.getArray()) {
                sum += countOnDemandLeaves(child);
            }
            return sum;
        }
        if (type == JsonType.OBJECT) {
            long sum = 0;
            OnDemandObject object = value.getObject();
            for (OnDemandField field : object) {
                sum += countOnDemandLeaves(field.value());
            }
            return sum;
        }
        return 1;
    }

    /** Jackson tree binding: {@code readTree} materialises the whole {@code JsonNode} graph. */
    public long countJacksonTree() {
        // Exact document bytes: Jackson needs no padding and must not see the NUL tail.
        // Jackson 3 surfaces malformed input as an unchecked JacksonException.
        return countJsonNodes(objectMapper.readTree(bytes));
    }

    private static long countJsonNodes(JsonNode node) {
        if (node.isContainer()) {
            long sum = 0;
            for (JsonNode child : node) {
                sum += countJsonNodes(child);
            }
            return sum;
        }
        return 1;
    }

    /** Jackson streaming: pull every token, count the value ones, allocate almost nothing. */
    public long countJacksonStream() {
        long values = 0;
        try (JsonParser parser = objectMapper.createParser(bytes)) {
            while (parser.nextToken() != null) {
                JsonToken token = parser.currentToken();
                // PROPERTY_NAME == the old FIELD_NAME token; containers' start/end are not values.
                if (!token.isStructStart() && token != JsonToken.PROPERTY_NAME
                        && !token.isStructEnd()) {
                    values++;
                }
            }
        }
        return values;
    }
}
