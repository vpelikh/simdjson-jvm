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
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.benchmark.harness.DiffResults.DiffFlags;
import org.simdjson.benchmark.harness.WorkloadHarness;
import org.simdjson.dom.DomArray;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.JsonType;
import org.simdjson.ondemand.OnDemandArray;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;
import org.simdjson.ondemand.RawJsonString;

import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/json2msgpack/}: convert a JSON document into MessagePack.
 *
 * <p>Reference: {@code json2msgpack/simdjson_dom.h}; implementation under test:
 * {@code json2msgpack/simdjson_ondemand.h}. The C++ harness diffs only the output <em>size</em>
 * ({@code diff_results(result.size(), reference.result.size())}), so this port validates the
 * produced byte count, matching the upstream contract.
 *
 * <p>The MessagePack writer follows the C++ encoder exactly: fixed-width headers
 * ({@code 0xdd}/{@code 0xdf} for arrays/objects with a 32-bit count, {@code 0xdb} for strings,
 * {@code 0xcb} for doubles, {@code 0xc0}/{@code 0xc2}/{@code 0xc3} for null/false/true).
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class JsonToMsgpackBenchmark {

    @Param({"dom", "ondemand"})
    public String impl;

    private byte[] bytes;
    private DomParser domParser;
    private OnDemandParser onDemandParser;
    private WorkloadHarness.Reference<Integer> reference;

    @Setup(Level.Trial)
    public void setup() {
        impl = WorkloadHarness.defaultParam(impl, "dom");
        bytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        domParser = new DomParser(bytes.length + 1024);
        onDemandParser = new OnDemandParser(bytes.length + 1024);
        reference = WorkloadHarness.reference(this::runDom);
        if ("ondemand".equals(impl)) {
            reference.validate(runOnDemand(), DiffFlags.NONE);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        domParser.close();
        onDemandParser.close();
    }

    @Benchmark
    public int run(Blackhole bh) {
        int size = "dom".equals(impl) ? runDom() : runOnDemand();
        bh.consume(size);
        return size;
    }

    /** Reference: {@code json2msgpack/simdjson_dom.h}. */
    public int runDom() {
        MsgpackWriter writer = new MsgpackWriter();
        DomElement doc = domParser.parse(bytes, bytes.length);
        writeDom(writer, doc);
        return writer.size();
    }

    /** Implementation under test: {@code json2msgpack/simdjson_ondemand.h}. */
    public int runOnDemand() {
        MsgpackWriter writer = new MsgpackWriter();
        OnDemandDocument doc = onDemandParser.iterate(bytes);
        if (doc.isScalar()) {
            writeScalar(writer, doc.type(), doc);
        } else {
            writeOnDemand(writer, new OnDemandValueAccess(doc));
        }
        return writer.size();
    }

    // ------------------------------------------------------------------
    // DOM encoder
    // ------------------------------------------------------------------

    private static void writeDom(MsgpackWriter w, DomElement element) {
        switch (element.type()) {
            case ARRAY -> {
                DomArray array = element.getArray();
                w.writeArrayHeader(array.size());
                for (DomElement child : array) {
                    writeDom(w, child);
                }
            }
            case OBJECT -> {
                DomObject object = element.getObject();
                w.writeMapHeader(object.size());
                for (var field : object) {
                    w.writeString(field.key());
                    writeDom(w, field.value());
                }
            }
            case DOUBLE -> w.writeDouble(element.getDouble());
            case INT64, UINT64 -> w.writeDouble(element.getInt64());
            case STRING -> w.writeString(element.getString());
            case BOOL -> w.writeBool(element.getBool());
            case NULL_VALUE -> w.writeNull();
            default -> w.writeString(element.toJsonString());
        }
    }

    // ------------------------------------------------------------------
    // On-demand encoder
    // ------------------------------------------------------------------

    /** A tiny adapter so the encoder can be written once against a common interface. */
    private interface ValueSource {
        JsonType type();

        double asDouble();

        String asString();

        boolean asBool();

        OnDemandArray array();

        OnDemandObject object();

        /** The raw, unescaped string content for a JSON string. */
        String rawString();
    }

    private record OnDemandValueAccess(OnDemandDocument doc) implements ValueSource {
        @Override
        public JsonType type() {
            return doc.type();
        }

        @Override
        public double asDouble() {
            return doc.getDouble();
        }

        @Override
        public String asString() {
            return doc.getString();
        }

        @Override
        public boolean asBool() {
            return doc.getBool();
        }

        @Override
        public OnDemandArray array() {
            return doc.getArray();
        }

        @Override
        public OnDemandObject object() {
            return doc.getObject();
        }

        @Override
        public String rawString() {
            return doc.getString();
        }
    }

    private record WrappedValue(OnDemandValue value) implements ValueSource {
        @Override
        public JsonType type() {
            return value.type();
        }

        @Override
        public double asDouble() {
            return value.getDouble();
        }

        @Override
        public String asString() {
            return value.getString();
        }

        @Override
        public boolean asBool() {
            return value.getBool();
        }

        @Override
        public OnDemandArray array() {
            return value.getArray();
        }

        @Override
        public OnDemandObject object() {
            return value.getObject();
        }

        @Override
        public String rawString() {
            return value.getString();
        }
    }

    private static void writeOnDemand(MsgpackWriter w, ValueSource value) {
        // Scalars are handled by the caller (write_scalar in C++); only containers recurse.
        switch (value.type()) {
            case ARRAY -> {
                OnDemandArray array = value.array();
                long count = array.countElements();
                int header = w.writeArrayHeader(count);
                long seen = 0;
                for (OnDemandValue child : array) {
                    seen++;
                    writeOnDemand(w, new WrappedValue(child));
                }
                if (seen != count) {
                    throw new IllegalStateException("array element count mismatch");
                }
                w.patchCount(header, (int) count);
            }
            case OBJECT -> {
                OnDemandObject object = value.object();
                long count = object.countFields();
                int header = w.writeMapHeader(count);
                for (var field : object) {
                    w.writeString(field.value() != null ? field.unescapedKey() : "");
                    writeOnDemand(w, new WrappedValue(field.value()));
                }
                w.patchCount(header, (int) count);
            }
            default -> writeScalar(w, value.type(), value);
        }
    }

    private static void writeScalar(MsgpackWriter w, JsonType type, ValueSource value) {
        switch (type) {
            case NUMBER -> w.writeDouble(value.asDouble());
            case STRING -> w.writeString(value.rawString());
            case BOOLEAN -> w.writeBool(value.asBool());
            case NULL -> w.writeNull();
            default -> throw new IllegalStateException("not a scalar: " + type);
        }
    }

    private static void writeScalar(MsgpackWriter w, JsonType type, OnDemandDocument doc) {
        switch (type) {
            case NUMBER -> w.writeDouble(doc.getDouble());
            case STRING -> w.writeString(doc.getString());
            case BOOLEAN -> w.writeBool(doc.getBool());
            case NULL -> {
                if (doc.isNull()) {
                    w.writeNull();
                }
            }
            default -> throw new IllegalStateException("not a scalar: " + type);
        }
    }

    /** A growable MessagePack writer (port of the C++ {@code simdjson2msgpack} buffer helpers). */
    static final class MsgpackWriter {
        private byte[] buf = new byte[1 << 16];
        private int size;

        int size() {
            return size;
        }

        private void ensure(int extra) {
            if (size + extra > buf.length) {
                int newCap = Math.max(buf.length * 2, size + extra);
                buf = java.util.Arrays.copyOf(buf, newCap);
            }
        }

        private void writeByte(int b) {
            ensure(1);
            buf[size++] = (byte) b;
        }

        void writeDouble(double d) {
            writeByte(0xcb);
            ensure(8);
            long bits = Double.doubleToRawLongBits(d);
            for (int i = 7; i >= 0; i--) {
                buf[size++] = (byte) (bits >>> (i * 8));
            }
        }

        void writeBool(boolean b) {
            writeByte(0xc2 + (b ? 1 : 0));
        }

        void writeNull() {
            writeByte(0xc0);
        }

        /** Write a {@code 0xdd} array header; returns the offset of the 32-bit count for patching. */
        int writeArrayHeader(long count) {
            writeByte(0xdd);
            return reserveCount();
        }

        /** Write a {@code 0xdf} map header; returns the offset of the 32-bit count for patching. */
        int writeMapHeader(long count) {
            writeByte(0xdf);
            return reserveCount();
        }

        private int reserveCount() {
            ensure(4);
            int at = size;
            size += 4;
            return at;
        }

        /** Patch a previously reserved big-endian 32-bit count. */
        void patchCount(int at, int count) {
            buf[at] = (byte) (count >>> 24);
            buf[at + 1] = (byte) (count >>> 16);
            buf[at + 2] = (byte) (count >>> 8);
            buf[at + 3] = (byte) count;
        }

        /** Write a {@code 0xdb} string with a big-endian 32-bit byte length. */
        void writeString(String s) {
            byte[] utf8 = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            writeByte(0xdb);
            int at = reserveCount();
            ensure(utf8.length);
            System.arraycopy(utf8, 0, buf, size, utf8.length);
            size += utf8.length;
            patchCount(at, utf8.length);
        }
    }

    /** Keeps the {@link RawJsonString} import meaningful (the C++ encoder works on raw strings). */
    static void unused(RawJsonString raw) {
        // no-op
    }
}