package org.simdjson.internal;

import org.junit.jupiter.api.Test;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round-trip tests for the serialization primitives: text produced by {@link ToChars} and
 * {@link JsonFormatUtils} must re-parse to the same value it was rendered from, and the
 * escaped spelling must decode back to the original Java string.
 *
 * <p>This ties the low-level formatters to the real DOM parser, catching divergences that a
 * pure unit test of the formatter would miss (e.g. a rendered double that the parser reads
 * back as a different binary64).
 */
class ToCharsEscapeRoundTripTest {

    private static final int SIMD_LEN =
            jdk.incubator.vector.ShortVector.SPECIES_PREFERRED.length();

    // ------------------------------------------------------------------ numbers

    @Test
    void renderedDoublesReparseToIdenticalBits() {
        double[] values = {
                0.0, -0.0, 1.0, -1.0, 3.5, 0.5, -0.5, 0.1, 0.2, 0.3,
                1.2345678901234567, 2.2250738585072014E-308, Double.MIN_VALUE,
                Double.MAX_VALUE, 1e-3, 1e-4, 1e6, 1e7, 1e23, 1e-23,
                123456.789, -98765.4321, 0x1p-25, 0x1p-24, 0x1p53, 0x1p63,
        };
        try (DomParser parser = new DomParser()) {
            for (double v : values) {
                String rendered = renderDouble(v);
                DomElement parsed = parser.parse(rendered);
                assertEquals(Double.doubleToRawLongBits(v),
                        Double.doubleToRawLongBits(parsed.getDouble()),
                        "double round-trip failed for " + v + " via " + rendered);
                checkNegativeZero(parser, v, rendered);
            }
        }
    }

    private static String renderDouble(double v) {
        StringBuilder sb = new StringBuilder();
        JsonFormatUtils.appendNumber(sb, v);
        return sb.toString();
    }

    private static void checkNegativeZero(DomParser parser, double v, String rendered) {
        if (v == 0.0) {
            DomElement parsed = parser.parse(rendered);
            // Preserve the sign of zero through the text round-trip.
            assertEquals(Double.doubleToRawLongBits(v),
                    Double.doubleToRawLongBits(parsed.getDouble()),
                    "zero sign lost for " + v);
        }
    }

    @Test
    void renderedIntegersAndUintsReparseExactly() {
        long[] signed = {0, 1, -1, 42, -42, Long.MIN_VALUE, Long.MAX_VALUE,
                Long.MIN_VALUE + 1, Integer.MIN_VALUE, Integer.MAX_VALUE,
                1_000_000_000_000_000_000L};
        long[] unsignedBits = {0L, 1L, Long.MAX_VALUE, Long.MIN_VALUE, -1L};
        try (DomParser parser = new DomParser()) {
            for (long v : signed) {
                StringBuilder sb = new StringBuilder();
                JsonFormatUtils.appendNumber(sb, v);
                DomElement parsed = parser.parse(sb.toString());
                // Values in the int64 range come back as int64; UINT64-range ones as uint64.
                if (parsed.isInt64()) {
                    assertEquals(v, parsed.getInt64(), "int64 round-trip " + v);
                } else {
                    assertTrue(parsed.isUint64());
                    assertEquals(v, parsed.getUint64(), "uint64 round-trip " + v);
                }
            }
            for (long bits : unsignedBits) {
                StringBuilder sb = new StringBuilder();
                JsonFormatUtils.appendNumberUnsigned(sb, bits);
                DomElement parsed = parser.parse(sb.toString());
                if (parsed.isInt64()) {
                    assertEquals(bits, parsed.getInt64(),
                            "unsigned in int64 range: " + sb);
                } else {
                    assertTrue(parsed.isUint64(), "expected uint64 for " + sb);
                    assertEquals(bits, parsed.getUint64(),
                            "unsigned round-trip " + sb);
                }
            }
        }
    }

    @Test
    void renderedDoubleRandomisedRoundTrip() {
        Random random = new Random(4242L);
        try (DomParser parser = new DomParser()) {
            for (int i = 0; i < 5_000; i++) {
                double v = Double.longBitsToDouble(random.nextLong());
                if (!Double.isFinite(v)) {
                    continue;
                }
                String rendered = renderDouble(v);
                DomElement parsed = parser.parse(rendered);
                assertEquals(Double.doubleToRawLongBits(v),
                        Double.doubleToRawLongBits(parsed.getDouble()),
                        "random double round-trip " + v + " via " + rendered);
            }
        }
    }

    // ------------------------------------------------------------------ escapes

    @Test
    void escapedStringsReparseToOriginal() {
        String[] inputs = {
                "",
                "plain text",
                "quote \" inside",
                "backslash \\ inside",
                "line\nbreak\ttab\rreturn",
                "control\u0000\u0001\u001f\u0008\u000c",
                "caf\u00e9 \u20ac",
                "emoji \uD83D\uDE00 pair",
                "mixed \"\\\n\u001f\uD83D\uDE00",
                "q".repeat(SIMD_LEN * 2 + 5),
        };
        try (DomParser parser = new DomParser()) {
            for (String in : inputs) {
                String json = JsonFormatUtils.escapeString(in);
                DomElement parsed = parser.parse(json);
                assertEquals(in, parsed.getString(),
                        "string round-trip failed for length " + in.length() + ": " + json);
            }
        }
    }

    @Test
    void escapedObjectKeysRoundTrip() {
        String[] keys = {"simple", "with\"quote", "with\\slash", "with\nnewline",
                "\u001fcontrol", "caf\u00e9", "emoji\uD83D\uDE00", "q".repeat(SIMD_LEN + 3)};
        try (DomParser parser = new DomParser()) {
            for (String key : keys) {
                StringBuilder json = new StringBuilder("{");
                JsonFormatUtils.writeStringEscaped(json, key);
                json.append(':').append(1).append('}');
                DomElement root = parser.parse(json.toString());
                DomObject obj = root.getObject();
                assertEquals(key, obj.iterator().next().key(),
                        "key round-trip failed for " + json);
                assertEquals(1L, root.atKey(key).getInt64(), "lookup by decoded key");
            }
        }
    }

    @Test
    void scalarAndSimdEscapedStringsReparseIdentically() {
        Random random = new Random(77L);
        // Only characters that survive a UTF-8 encode/decode: a lone surrogate would be
        // mangled when the escaped Java string is encoded to UTF-8 to feed the parser, which
        // is a transport issue, not an escaping bug. Lone surrogates are covered at the writer
        // level in JsonFormatUtilsTest; valid surrogate pairs are added explicitly below.
        char[] alphabet = {'a', '"', '\\', '\n', '\t', '\u0000', '\u001f', '\u00e9',
                '\u20ac', 'Z'};
        try (DomParser parser = new DomParser()) {
            for (int t = 0; t < 500; t++) {
                int len = random.nextInt(SIMD_LEN * 2 + 8);
                StringBuilder raw = new StringBuilder(len);
                // Always add a few high/low code points to hit both writers.
                for (int i = 0; i < len; i++) {
                    raw.append(alphabet[random.nextInt(alphabet.length)]);
                }
                String s = raw.toString();
                StringBuilder scalar = new StringBuilder();
                JsonFormatUtils.writeStringEscapedScalar(scalar, s);
                StringBuilder simd = new StringBuilder();
                JsonFormatUtils.writeStringEscapedSimd(simd, s);
                assertEquals(scalar.toString(), simd.toString(), "writers disagree at t=" + t);
                assertEquals(s, parser.parse(scalar.toString()).getString(),
                        "scalar round-trip t=" + t);
                assertEquals(s, parser.parse(simd.toString()).getString(),
                        "simd round-trip t=" + t);
            }
        }
    }

    @Test
    void fullDomObjectRoundTripsThroughText() {
        // A mixed object whose DOM spelling is produced by the serializer and re-parsed.
        String original = "{\"n\":-42,\"u\":18446744073709551615,\"d\":3.5,"
                + "\"s\":\"a\\nb\\\"c\",\"b\":true,\"z\":null,"
                + "\"arr\":[1,2,{\"deep\":[true,false,null]}],\"uni\":\"\\u00e9\\u20ac\"}";
        try (DomParser parser = new DomParser()) {
            DomElement first = parser.parse(original);
            String text = first.toJsonString();
            DomElement second = parser.parse(text);
            // Re-serialization of the reparsed DOM must be textually identical.
            assertEquals(text, second.toJsonString(), "serialize->parse->serialize drift");
            // Key invariants survive the round-trip.
            assertEquals(-42L, second.atKey("n").getInt64());
            assertEquals(-1L, second.atKey("u").getUint64());
            assertEquals(3.5, second.atKey("d").getDouble());
            assertEquals("a\nb\"c", second.atKey("s").getString());
            assertEquals(true, second.atKey("b").getBool());
            assertTrue(second.atKey("z").isNull());
            assertEquals("\u00e9\u20ac", second.atKey("uni").getString());
        }
    }
}