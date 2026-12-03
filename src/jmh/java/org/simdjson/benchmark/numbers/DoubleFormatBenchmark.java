package org.simdjson.benchmark.numbers;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.simdjson.builder.JsonStringBuilder;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.FracturedJson;
import org.simdjson.dom.FracturedJsonOptions;
import org.simdjson.dom.NumberListAlignment;

import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Cost of turning binary64 values into JSON text, measured through the public serialization
 * surface only, so the numbers describe what callers actually pay.
 *
 * <p>{@link #builderAppendsDoubles} is the plain write path: every value goes through the
 * canonical shortest-decimal formatter into a shared buffer. {@link #fracturedTableOfDoubles}
 * is the formatted-output path, where each value's rendered width is first estimated for column
 * alignment and then rendered again by the fractured writer, so both the width estimate and the
 * rendering show up in its cost.
 *
 * <p>{@link #compactArrayOfDoubles} formats the same document with column alignment turned off. It
 * is the control: nothing about the number path changes between it and the table lane, so a delta
 * that shows up in both has to come from the formatter rather than from layout.
 *
 * <p>Corpora cover the shapes real documents show: prices (two decimals, few significant digits),
 * mixed (three decimals around zero), and random bit patterns (worst case, 17 significant digits
 * and exponential notation). Values are generated from a fixed seed, so a run is reproducible and
 * two runs on different builds are comparable.
 *
 * <p>Number sizing is where this lane earns its keep: formatting measures a value's width before
 * deciding layout, so {@code gc.alloc.rate.norm} here reports the cost of numbers that were
 * measured but never written. Run it with the allocator profiler to separate the two:
 *
 * <pre>
 *   ./gradlew jmh -Pjmh.include=DoubleFormatBenchmark \
 *       -Pjmh.warmupIterations=5 -Pjmh.iterations=5 -Pjmh.profilers=gc
 * </pre>
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1)
public class DoubleFormatBenchmark {

    /** Doubles rendered per builder operation. */
    static final int COUNT = 4096;

    /** Rows in the table-formatted document; two fields each, one of them a double. */
    static final int TABLE_ROWS = 400;

    @org.openjdk.jmh.annotations.Param({"prices", "mixed", "random"})
    public String corpus;

    private double[] values;
    private byte[] tableJson;
    private FracturedJsonOptions tableOptions;
    private DomParser parser;
    private int initialCapacity;

    @Setup(Level.Trial)
    public void setup() {
        Random r = new Random(corpus.hashCode() * 7919L + 13L);
        values = new double[COUNT];
        for (int i = 0; i < COUNT; i++) {
            double v = switch (corpus) {
                case "prices" -> ((i * 37 + 1) % 1_000_000) / 100.0;
                case "mixed" -> Math.round(r.nextDouble() * 1e6) / 1000.0;
                default -> randomFinite(r);
            };
            values[i] = v == 0 ? 1.0 : v;
        }

        StringBuilder doc = new StringBuilder(64 * TABLE_ROWS);
        doc.append('[');
        for (int i = 0; i < TABLE_ROWS; i++) {
            if (i > 0) {
                doc.append(',');
            }
            doc.append("{\"row\":").append(i)
                    .append(",\"value\":").append(Double.toString(values[i])).append('}');
        }
        doc.append(']');
        tableJson = doc.toString().getBytes(StandardCharsets.UTF_8);
        parser = new DomParser(tableJson.length + 4096);
        initialCapacity = 24 * COUNT;

        tableOptions = new FracturedJsonOptions();
        tableOptions.setEnableTableFormat(true);
        tableOptions.setMaxTableRowComplexity(8);
        tableOptions.setMaxTotalLineLength(120);
        tableOptions.setNumberAlignment(NumberListAlignment.RIGHT);

        // Fail loudly rather than measuring a silently different pipeline: the table options
        // must actually expand the array onto multiple lines.
        String probe = FracturedJson.fracturedJson(parser.parse(tableJson), tableOptions);
        if (!probe.startsWith("[") || probe.indexOf(10) < 0 || probe.indexOf("row") < 0) {
            throw new IllegalStateException("table layout did not engage: " + probe.substring(0,
                    Math.min(probe.length(), 120)));
        }
    }

    private static double randomFinite(Random r) {
        long bits;
        do {
            bits = r.nextLong();
        } while (((bits >>> 52) & 0x7ffL) < 1 || ((bits >>> 52) & 0x7ffL) > 2045);
        return Double.longBitsToDouble(bits);
    }

    /** The write path: render every double into one growing buffer. */
    @Benchmark
    @OperationsPerInvocation(COUNT)
    public int builderAppendsDoubles() {
        JsonStringBuilder out = new JsonStringBuilder(initialCapacity);
        for (double v : values) {
            out.append(v);
            out.appendComma();
        }
        return out.toString().length();
    }

    /** The formatted-output path: width estimation for aligned columns, then rendering. */
    @Benchmark
    public int fracturedTableOfDoubles() {
        DomElement doc = parser.parse(tableJson);
        return FracturedJson.fracturedJson(doc, tableOptions).length();
    }

    /** Control: the same table without column alignment, so no width estimation happens. */
    @Benchmark
    public int compactArrayOfDoubles() {
        DomElement doc = parser.parse(tableJson);
        FracturedJsonOptions plain = new FracturedJsonOptions();
        plain.setMaxInlineComplexity(64);
        plain.setMaxTotalLineLength(4000);
        return FracturedJson.fracturedJson(doc, plain).length();
    }
}
