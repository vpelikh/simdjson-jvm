package org.simdjson.fuzz;

import org.simdjson.PaddedString;
import org.simdjson.PaddedStringBuilder;
import org.simdjson.Simdjson;
import org.simdjson.StreamFormat;
import org.simdjson.dom.DomDocumentStream;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.KeyValuePair;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;
import org.simdjson.generic.stage1.Utf8Validator;

import java.lang.foreign.MemorySegment;
import java.util.List;

/**
 * Ports of the C++ {@code fuzz/*.cpp} libFuzzer targets to callable Java methods.
 *
 * <p>The C++ targets are entry points
 * {@code extern "C" int LLVMFuzzerTestOneInput(const uint8_t *Data, size_t Size)} invoked by
 * libFuzzer; the port keeps the same body but exposes each as a plain method so the seeded
 * harness in {@code SeededFuzzTest} (and optionally Jazzer) can drive them. Every target is
 * total: a malformed document returns normally rather than throwing, matching the C++ targets
 * which return {@code 0} on error.
 *
 * <p>The port has a single SIMD backend, so {@code fuzz_implementations} (which cross-checks the
 * haswell/westmere/fallback kernels) collapses to a plain parse; it is kept for parity.
 */
public final class FuzzTargets {

    private FuzzTargets() {
        // utility class
    }

    // ---------------------------------------------------------------- fuzz_parser

    /** Port of {@code fuzz_parser.cpp}: parse and discard. */
    public static void parser(byte[] data) {
        try (DomParser parser = new DomParser()) {
            parser.parse(data);
        } catch (RuntimeException e) {
            // a fuzz target must never fail on malformed input
        }
    }

    // ---------------------------------------------------------------- fuzz_padded

    /** Port of {@code fuzz_padded.cpp}: exercise the padded-string lifecycle. */
    public static void padded(byte[] data) {
        FuzzData fd = new FuzzData(data);
        int action = fd.getInt(0, 10);
        // C++ reads both as get<size_t>() (8 bytes each); mirror the width so the byte stream
        // position matches.
        long s1 = fd.getUint64();
        long s2 = fd.getUint64();
        try {
            switch (action) {
                case 0 -> {
                    // construct a padded string of the given (bounded) length
                    PaddedString p = PaddedString.of(new byte[boundedLength(s1)]);
                    p.close();
                }
                case 1 -> {
                    PaddedString p1 = PaddedString.of(new byte[boundedLength(s1)]);
                    PaddedString p2 = PaddedString.of(new byte[boundedLength(s2)]);
                    // Java has no move assignment; both are released independently.
                    p1.close();
                    p2.close();
                }
                case 3 -> {
                    PaddedString p = PaddedString.of(new byte[boundedLength(s1)]);
                    p.data();
                    p.close();
                }
                case 4 -> {
                    PaddedString p = PaddedString.of(new byte[boundedLength(s1)]);
                    p.view().length();
                    p.close();
                }
                case 5 -> {
                    // load from a temp file whose content is the fuzz remainder.
                    byte[] content = fd.remainderAsBytes();
                    java.nio.file.Path tmp = java.nio.file.Files.createTempFile("fuzz_padded", ".tmp");
                    try {
                        java.nio.file.Files.write(tmp, content);
                        try (PaddedString p = PaddedString.load(tmp)) {
                            p.length();
                        }
                    } finally {
                        java.nio.file.Files.deleteIfExists(tmp);
                    }
                }
                case 6 -> {
                    // padded_string_builder append/build
                    byte[] content = fd.remainderAsBytes();
                    try (PaddedStringBuilder builder = new PaddedStringBuilder()) {
                        builder.append(content, content.length);
                        builder.length();
                        try (PaddedString built = builder.build()) {
                            built.length();
                        }
                    }
                }
                case 7 -> {
                    byte[] content = fd.remainderAsBytes();
                    try (PaddedString p = PaddedString.of(content)) {
                        p.view().asString();
                    }
                }
                default -> {
                    // no-op
                }
            }
        } catch (RuntimeException | java.io.IOException e) {
            // tolerate errors, as the C++ target does
        }
    }

    // -------------------------------------------------------------- fuzz_ondemand

    /** Port of {@code fuzz_ondemand.cpp}: iterate the root and touch values. */
    public static void onDemand(byte[] data) {
        FuzzData fd = new FuzzData(data);
        int action = fd.getInt(0, 12);
        List<byte[]> strings = fd.splitIntoStrings();
        byte[] json = strings.isEmpty() ? new byte[0] : strings.get(0);
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(json);
            java.util.Iterator<OnDemandValue> it = doc.iterateArray();
            while (it.hasNext()) {
                OnDemandValue item = it.next();
                switch (action) {
                    case 0 -> ignore(() -> item.getString());
                    case 1 -> ignore(item::getBool);
                    case 2 -> ignore(() -> item.getArray());
                    case 3 -> ignore(item::getInt64);
                    case 4 -> ignore(item::getDouble);
                    case 5 -> ignore(() -> item.getObject());
                    case 6 -> ignore(item::getUint64);
                    case 7 -> ignore(() -> item.getRawJsonString());
                    case 8 -> item.isNull();
                    case 11 -> {
                        for (OnDemandValue e : item.getArray()) {
                            e.isNull();
                        }
                    }
                    default -> {
                        // 9/10 (begin/end) have no direct Java analogue in this port
                    }
                }
            }
        } catch (RuntimeException e) {
            // tolerate
        }
    }

    // ---------------------------------------------------------------- fuzz_ndjson

    /** Port of {@code fuzz_ndjson.cpp}: two parse_many passes must agree. */
    public static void ndjson(byte[] data) {
        FuzzData fd = new FuzzData(data);
        long batchSize = fd.getInt(0, 1000);
        byte[] json = fd.remainderAsBytes();
        try (DomParser parser = new DomParser()) {
            // C++ semantics: a failure of the FIRST parse_many is tolerated (return 0), but once
            // the first pass succeeds the second MUST also succeed and the two must agree
            // (EXIT_FAILURE otherwise). So only the first pass is allowed to throw.
            long[] first;
            try {
                first = runStream(parser, json, batchSize);
            } catch (RuntimeException e) {
                return; // the C++ target returns 0 here
            }
            long[] second = runStream(parser, json, batchSize); // a throw here is a real finding
            if (first[0] != second[0] || first[1] != second[1]) {
                throw new AssertionError("parse_many passes disagree: " + first[0] + "/" + first[1]
                        + " vs " + second[0] + "/" + second[1]);
            }
        }
    }

    private static long[] runStream(DomParser parser, byte[] json, long batchSize) {
        long total = 0;
        long bools = 0;
        try (DomDocumentStream stream = parser.parseMany(json, batchSize, StreamFormat.WHITESPACE_DELIMITED)) {
            for (DomElement doc : stream) {
                total++;
                if (doc.isBool()) {
                    bools++;
                }
            }
        }
        return new long[]{total, bools};
    }

    // ---------------------------------------------------------------- fuzz_minify

    /** Port of {@code fuzz_minify.cpp}: parse then minify. */
    public static void minify(byte[] data) {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(data);
            root.minify();
        } catch (RuntimeException e) {
            // tolerate
        }
    }

    // ------------------------------------------------------------ fuzz_minifyimpl

    /** Port of {@code fuzz_minifyimpl.cpp}: minify directly, output must never grow. */
    public static void minifyImpl(byte[] data) {
        try {
            MemorySegment src = MemorySegment.ofArray(data);
            int padded = data.length + 64;
            try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
                MemorySegment dst = arena.allocate(padded);
                long written = Simdjson.minify(src, data.length, dst);
                if (written > data.length) {
                    throw new AssertionError("minify grew the document: " + data.length
                            + " -> " + written);
                }
            }
        } catch (AssertionError ae) {
            throw ae;
        } catch (RuntimeException e) {
            // minify() reports errors via ErrorCode; tolerate them
        }
    }

    // ------------------------------------------------------------------ fuzz_dump

    /** Port of {@code fuzz_dump.cpp}: serialize the parsed tree. */
    public static void dump(byte[] data) {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(data);
            root.toJsonString();
            root.prettify();
        } catch (RuntimeException e) {
            // tolerate
        }
    }

    // --------------------------------------------------------- fuzz_dump_raw_tape

    /**
     * Port of {@code fuzz_dump_raw_tape.cpp}. The Java port has no public raw-tape dump, so this
     * drives the closest equivalent: full serialization of the parsed tree (the DOM tape walk).
     */
    public static void dumpRawTape(byte[] data) {
        dump(data);
    }

    // ------------------------------------------------------------ fuzz_print_json

    /** Port of {@code fuzz_print_json.cpp}: recursively walk and print the elements. */
    public static void printJson(byte[] data) {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(data);
            StringBuilder out = new StringBuilder();
            printJson(out, root);
        } catch (RuntimeException e) {
            // tolerate
        }
    }

    private static void printJson(StringBuilder out, DomElement element) {
        if (element.isArray()) {
            out.append('[');
            for (DomElement child : element.getArray()) {
                printJson(out, child);
                out.append(',');
            }
            out.append(']');
        } else if (element.isObject()) {
            out.append('{');
            for (KeyValuePair field : element.getObject()) {
                out.append('"').append(field.key()).append("\": ");
                printJson(out, field.value());
            }
            out.append('}');
        } else if (element.isString()) {
            out.append(element.getString()).append('\n');
        } else if (element.isBool()) {
            out.append(element.getBool()).append('\n');
        } else if (element.isNull()) {
            out.append("null\n");
        } else if (element.isDouble()) {
            out.append(element.getDouble()).append('\n');
        } else if (element.isUint64()) {
            out.append(element.getUint64()).append('\n');
        } else if (element.isNumber()) {
            out.append(element.getInt64()).append('\n');
        }
    }

    // --------------------------------------------------------------- fuzz_element

    /** Port of {@code fuzz_element.cpp}: invoke one element accessor selected by the input. */
    public static void element(byte[] data) {
        FuzzData fd = new FuzzData(data);
        int action = fd.getInt(0, 31);
        // selecttype (0..7) is consumed to mirror the C++ byte stream; the index is kept for
        // case 28, exactly as the C++ target reads it once and reuses it.
        fd.getInt(0, 7);
        long index = fd.getUint64();
        List<byte[]> strings = fd.splitIntoStrings();
        if (strings.isEmpty()) {
            return;
        }
        byte[] str = strings.get(0);
        byte[] json = strings.size() > 1 ? strings.get(1) : new byte[0];

        try (DomParser parser = new DomParser()) {
            DomElement e = parser.parse(json);
            switch (action) {
                case 0 -> e.type();
                case 1 -> ignore(() -> e.getArray());
                case 2 -> ignore(() -> e.getObject());
                case 3 -> ignore(e::getString);
                case 4 -> e.getStringLength();
                case 5 -> ignore(e::getString);
                case 6 -> ignore(e::getInt64);
                case 7 -> ignore(e::getUint64);
                case 8 -> ignore(e::getDouble);
                case 9 -> ignore(e::getBool);
                case 10 -> e.isArray();
                case 11 -> e.isObject();
                case 12 -> e.isString();
                case 13 -> e.isInt64();
                case 14 -> e.isUint64();
                case 15 -> e.isDouble();
                case 16 -> e.isNumber();
                case 17 -> e.isBool();
                case 18 -> e.isNull();
                case 25 -> {
                    // CASE2(25, [str]) -- "element[str]" (operator[] with a string key)
                    ignore(() -> e.atKey(new String(str, java.nio.charset.StandardCharsets.UTF_8)));
                }
                case 26 -> ignore(() -> e.atPointer(new String(str, java.nio.charset.StandardCharsets.UTF_8)));
                case 28 -> ignore(() -> e.at(index));
                case 29 -> ignore(() -> e.atKey(new String(str, java.nio.charset.StandardCharsets.UTF_8)));
                case 30 -> ignore(() -> e.atKeyCaseInsensitive(
                        new String(str, java.nio.charset.StandardCharsets.UTF_8)));
                case 31 -> dump(data);
                default -> {
                    // 19/20/21/22/23/24 (is<>/get<>/tie/static_cast/begin/end) have no
                    // direct Java analogue; skip like the C++ default branch.
                }
            }
        } catch (RuntimeException e) {
            // tolerate (the C++ target catches std::exception and continues)
        }
    }

    // ------------------------------------------------------------ fuzz_atpointer

    /** Port of {@code fuzz_atpointer.cpp}: split input into a pointer and a document. */
    public static void atPointer(byte[] data) {
        FuzzData fd = new FuzzData(data);
        List<byte[]> strings = fd.splitIntoStrings();
        while (strings.size() < 2) {
            strings.add(new byte[0]);
        }
        byte[] json = strings.get(0);
        String pointer = new String(strings.get(1), java.nio.charset.StandardCharsets.UTF_8);
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(json);
            DomElement leaf = root.atPointer(pointer);
            leaf.getString();
        } catch (RuntimeException e) {
            // tolerate
        }
    }

    // -------------------------------------------------------------- fuzz_atpath

    /** Port of {@code fuzz_atpath.cpp}: split input into a JSONPath and a document. */
    public static void atPath(byte[] data) {
        FuzzData fd = new FuzzData(data);
        List<byte[]> strings = fd.splitIntoStrings();
        while (strings.size() < 2) {
            strings.add(new byte[0]);
        }
        byte[] json = strings.get(0);
        String path = new String(strings.get(1), java.nio.charset.StandardCharsets.UTF_8);

        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(json);
            try {
                DomElement leaf = root.atPath(path);
                probe(leaf);
            } catch (RuntimeException e) {
                // at_path errors are expected for arbitrary paths
            }
            try {
                for (DomElement match : root.atPathWithWildcard(path)) {
                    probe(match);
                }
            } catch (RuntimeException e) {
                // tolerate
            }
        } catch (RuntimeException e) {
            // tolerate
        }
    }

    private static void probe(DomElement e) {
        ignore(e::getString);
        ignore(e::getDouble);
        ignore(e::getBool);
        ignore(() -> e.getArray());
        ignore(() -> e.getObject());
    }

    // ---------------------------------------------------------------- fuzz_utf8

    /** Port of {@code fuzz_utf8.cpp}: compare the SIMD validator against a scalar reference. */
    public static void utf8(byte[] data) {
        boolean actual = Utf8Validator.validateUtf8(MemorySegment.ofArray(data), data.length);
        boolean reference = referenceValidateUtf8(data);
        if (actual != reference) {
            throw new AssertionError("UTF-8 validation mismatch: simd=" + actual
                    + " reference=" + reference + " for " + data.length + " bytes");
        }
    }

    // ------------------------------------------------------- fuzz_implementations

    /** Port of {@code fuzz_implementations.cpp}: a single backend, so this is a plain parse. */
    public static void implementations(byte[] data) {
        parser(data);
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Clamp a fuzz-derived 64-bit length to a small non-negative allocation size. The C++
     * {@code get<size_t>()} is unsigned; in Java the same bits may be a negative {@code long},
     * and a naive {@code (int) Math.min(value, LIMIT)} would truncate a large negative value to a
     * huge positive {@code int} (e.g. {@code (int) -2299483321145674293L == 1143813579}) and OOM.
     * Comparing unsigned keeps the cap meaningful for every input.
     */
    private static int boundedLength(long value) {
        final long limit = 4096L;
        long clamped = Long.compareUnsigned(value, limit) > 0 ? limit : value;
        return (int) clamped; // now in [0, limit]
    }

    private interface ThrowingRunnable {
        void run();
    }

    private static void ignore(ThrowingRunnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            // tolerate, mirroring the C++ noexcept / try-catch usage in the targets
        }
    }

    /**
     * Scalar reference UTF-8 validator, ported from the {@code basic_validate_utf8} in
     * {@code c++/tests/unicode_tests.cpp} (itself based on Google Fuchsia, Apache-2.0).
     */
    public static boolean referenceValidateUtf8(byte[] data) {
        int len = data.length;
        int pos = 0;
        while (pos < len) {
            int b = data[pos] & 0xFF;
            if (b < 0x80) {
                pos++;
            } else if ((b & 0xE0) == 0xC0) {
                int next = pos + 2;
                if (next > len || (data[pos + 1] & 0xC0) != 0x80) {
                    return false;
                }
                int codePoint = ((b & 0x1F) << 6) | (data[pos + 1] & 0x3F);
                if (codePoint < 0x80 || codePoint > 0x7FF) {
                    return false;
                }
                pos = next;
            } else if ((b & 0xF0) == 0xE0) {
                int next = pos + 3;
                if (next > len
                        || (data[pos + 1] & 0xC0) != 0x80
                        || (data[pos + 2] & 0xC0) != 0x80) {
                    return false;
                }
                int codePoint = ((b & 0x0F) << 12)
                        | ((data[pos + 1] & 0x3F) << 6)
                        | (data[pos + 2] & 0x3F);
                if (codePoint < 0x800 || codePoint > 0xFFFF
                        || (codePoint > 0xD7FF && codePoint < 0xE000)) {
                    return false;
                }
                pos = next;
            } else if ((b & 0xF8) == 0xF0) {
                int next = pos + 4;
                if (next > len
                        || (data[pos + 1] & 0xC0) != 0x80
                        || (data[pos + 2] & 0xC0) != 0x80
                        || (data[pos + 3] & 0xC0) != 0x80) {
                    return false;
                }
                int codePoint = ((b & 0x07) << 18)
                        | ((data[pos + 1] & 0x3F) << 12)
                        | ((data[pos + 2] & 0x3F) << 6)
                        | (data[pos + 3] & 0x3F);
                // A 4-byte sequence must encode U+10000..U+10FFFF; anything below 0x10000 is
                // overlong. (The C++ reference in unicode_tests.cpp writes `< 0xffff`, an
                // off-by-one that accepts the overlong encoding of U+FFFF; upstream never sees
                // one because its generator biases the 0xF0 lead to a second byte >= 0x90. The
                // seeded/mutated harness does feed arbitrary bytes, so the bound is corrected
                // here to match the real `generic_validate_utf8` and this port's validator.)
                if (codePoint < 0x10000 || codePoint > 0x10FFFF) {
                    return false;
                }
                pos = next;
            } else {
                return false;
            }
        }
        return true;
    }
}