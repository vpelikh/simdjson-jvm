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
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.TimeUnit;

/**
 * Raw parse-pipeline throughput: simdjson-jvm DOM against Jackson 3 tree binding, with <em>no
 * document traversal in the measured region</em>. This is the symmetric-counterpart suite of
 * {@link JacksonParseBenchmark}: where that one exercises each library's read/navigation API
 * over every value (and therefore charges simdjson-jvm's lazy-view wrapper materialisation and
 * Jackson's pointer-chasing alike), this suite times only what both libraries must do to turn
 * bytes into their canonical in-memory model — tape construction vs {@code JsonNode} building —
 * consuming O(1) root metadata afterwards so nothing is dead-code-eliminated.
 *
 * <p>Arms ({@code impl}):
 * <ul>
 *   <li>{@code simdjson_dom} — {@code DomParser.parse} over a caller-padded buffer (stage 1 +
 *       stage 2, full tape), then root container size.</li>
 *   <li>{@code jackson_tree} — {@code ObjectMapper.readTree} over exact document bytes (Jackson
 *       cannot decouple its parse from its graph build — building the tree <em>is</em> its
 *       parse), then root container size.</li>
 * </ul>
 * Both arms must observe the same root arity; the Jackson arm is validated against the DOM
 * reference in {@link #setup()} before timing (port of the {@code diff_results} culture).
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class JacksonMaterializeBenchmark {

    /** simdjson's overshoot padding; kept local so the JMH source set needs no internals. */
    static final int PADDING = 64;

    /** Pipeline under measurement. */
    @Param({"simdjson_dom", "jackson_tree"})
    public String impl;

    /** Which corpus file to parse. */
    @Param({"twitter.json", "citm_catalog.json", "gsoc-2018.json", "numbers.json"})
    public String file;

    private byte[] bytes;
    private byte[] paddedBytes;
    private DomParser domParser;
    private ObjectMapper objectMapper;
    private WorkloadHarness.Reference<Long> reference;

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "simdjson_dom");
        bytes = BenchmarkData.loadBytes(file);
        paddedBytes = new byte[bytes.length + PADDING];
        System.arraycopy(bytes, 0, paddedBytes, 0, bytes.length);
        domParser = new DomParser(Math.max(bytes.length + PADDING, 1 << 20));
        objectMapper = JsonMapper.builder().build();
        if ("jackson_tree".equals(impl)) {
            // Validate eagerly so a misbuilt graph fails before any timing.
            reference = WorkloadHarness.reference(this::measureSimdjsonDom);
            reference.validate(measureJacksonTree(), DiffFlags.NONE);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
    }

    @Benchmark
    public long run(Blackhole bh) {
        long size = "jackson_tree".equals(impl) ? measureJacksonTree() : measureSimdjsonDom();
        bh.consume(size);
        return size;
    }

    /** Full tape construction (stage 1 + stage 2), then O(1) root metadata. Reference arm. */
    public long measureSimdjsonDom() {
        return rootArity(domParser.parse(paddedBytes, 0, bytes.length, false));
    }

    /** Full {@code JsonNode} graph construction — Jackson's parse <em>is</em> its build. */
    public long measureJacksonTree() {
        return rootArity(objectMapper.readTree(bytes));
    }

    private static long rootArity(DomElement root) {
        if (root.isArray()) {
            return root.getArray().size();
        }
        if (root.isObject()) {
            return root.getObject().size();
        }
        return 1;
    }

    private static long rootArity(JsonNode root) {
        return root.isContainer() ? root.size() : 1;
    }
}
