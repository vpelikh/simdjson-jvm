package org.simdjson.benchmark.domapi;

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
import org.simdjson.dom.DomArray;
import org.simdjson.dom.DomCursor;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.KeyValuePair;

import java.util.concurrent.TimeUnit;

/**
 * Traversing an already-parsed DOM: per-element views against one reused cursor.
 *
 * <p>Parsing costs roughly the same whichever way you then walk the tape, so this suite holds the
 * parse still — the document is parsed once per trial and only the walk is timed — and compares the
 * two idioms the public API offers for walking every node:
 *
 * <ul>
 *   <li>{@code viewsRecursive} — the natural shape: recurse through
 *       {@link DomElement#getArray() getArray()}/{@link DomElement#getObject() getObject()}, taking a
 *       {@link KeyValuePair} per object member. Each visited container produces an iterator plus a
 *       fresh view object per child, so allocation grows with the number of <em>elements</em>.</li>
 *   <li>{@code cursorPreorder} — one {@link DomCursor} obtained from the root and advanced with
 *       {@link DomCursor#nextInPreOrder()}: same visit order, same information at each node, zero
 *       per-node objects because the single cursor is repositioned in place.</li>
 * </ul>
 *
 * <p>Both arms must agree on what they counted, or {@link #setup()} fails the trial: the walk
 * differences are supposed to be about cost, never about results.
 *
 * <p>The interesting axis is bytes rather than nanoseconds. The cursor turns per-element allocation
 * into a constant, so on a document whose nodes dwarf the young generation the view arm pays GC that
 * the cursor arm does not; {@code -prof gc} reports both throughput and {@code B/op}. Read
 * throughput alone with care — this microbenchmark walks a hot, fully materialised tape, so the view
 * arm's objects are young-gen bumps that a real service would pay less favourably.
 *
 * <pre>{@code
 * ./gradlew jmhJar
 * java --add-modules=jdk.incubator.vector \
 *      -jar build/libs/simdjson-jvm-jmh.jar DomTraversalBenchmark -f 2 -wi 6 -i 10 -r 1s -prof gc
 * }</pre>
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 8, time = 1)
@Fork(1)
public class DomTraversalBenchmark {

    /** simdjson's overshoot padding; the corpus files are copied into a padded array once per trial. */
    private static final int PADDING = 64;

    /** Which corpus document is parsed once and then walked repeatedly. */
    @Param({BenchmarkData.TWITTER_JSON, BenchmarkData.CITM_CATALOG_JSON, BenchmarkData.NUMBERS_JSON})
    public String file;

    private DomParser parser;
    private DomElement root;

    /** Scalar leaves in {@link #root}; both arms must reproduce it exactly. */
    private long expectedLeaves;

    @Setup(Level.Trial)
    public void setup() {
        byte[] bytes = BenchmarkData.loadBytes(file);
        byte[] padded = new byte[bytes.length + PADDING];
        System.arraycopy(bytes, 0, padded, 0, bytes.length);

        parser = new DomParser(padded.length + 1024);
        // Spare == SIMDJSON_PADDING, so the parse borrows 'padded' instead of copying it.
        root = parser.parse(padded, 0, bytes.length, false);

        long viaViews = countLeavesWithViews(root);
        long viaCursor = countLeavesWithCursor(root);
        if (viaViews != viaCursor) {
            throw new IllegalStateException(file + ": the two traversals disagree — views="
                    + viaViews + " cursor=" + viaCursor);
        }
        expectedLeaves = viaViews;
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        parser.close();
    }

    /** Recursive descent through the per-element view objects. */
    @Benchmark
    public long viewsRecursive(Blackhole bh) {
        long leaves = countLeavesWithViews(root);
        bh.consume(leaves);
        return leaves;
    }

    /** The same walk driven by one cursor that is repositioned in place. */
    @Benchmark
    public long cursorPreorder(Blackhole bh) {
        long leaves = countLeavesWithCursor(root);
        bh.consume(leaves);
        return leaves;
    }

    /**
     * Views: every container yields an {@link java.util.Iterator} and every child a view object
     * ({@link DomElement} for array items, {@link KeyValuePair} plus its value view for members), so
     * the garbage produced scales with the element count.
     */
    private static long countLeavesWithViews(DomElement element) {
        if (element.isArray()) {
            long sum = 0;
            DomArray array = element.getArray();
            for (DomElement child : array) {
                sum += countLeavesWithViews(child);
            }
            return sum;
        }
        if (element.isObject()) {
            long sum = 0;
            DomObject object = element.getObject();
            for (KeyValuePair member : object) {
                sum += countLeavesWithViews(member.value());
            }
            return sum;
        }
        return 1;
    }

    /**
     * Cursor: one borrowed position advanced in preorder. Visit order matches
     * {@link #countLeavesWithViews} (containers before their children), and nothing is allocated per
     * node — the cursor is repositioned in place and reads the tape behind the scenes.
     */
    private static long countLeavesWithCursor(DomElement root) {
        DomCursor cursor = root.cursor();
        long leaves = 0;
        do {
            switch (cursor.type()) {
                case ARRAY, OBJECT -> {
                    // Containers are visited, never counted — same rule as the views walk.
                }
                default -> leaves++;
            }
        } while (cursor.nextInPreOrder());
        return leaves;
    }
}
