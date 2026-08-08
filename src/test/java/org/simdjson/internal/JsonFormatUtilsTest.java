package org.simdjson.internal;

import jdk.incubator.vector.ShortVector;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link JsonFormatUtils}: number formatting ({@code appendNumber} for
 * {@code long}/{@code unsigned}/{@code double}), {@link JsonFormatUtils#escapeString},
 * {@link JsonFormatUtils#trim}, and the agreement of the scalar and SIMD string escapers.
 *
 * <p>These tests target the shared serialization primitives used by the DOM, on-demand and
 * builder paths (issue #13, serialization).
 */
class JsonFormatUtilsTest {

    private static final int SIMD_LEN = ShortVector.SPECIES_PREFERRED.length();

    // ------------------------------------------------------------------ numbers

    @Test
    void appendNumberLongMatchesToCharsAndJava() {
        long[] values = {0, 1, -1, 9, 10, -10, 99, 100, 101, 1000, -1000,
                Integer.MAX_VALUE, Integer.MIN_VALUE,
                Long.MAX_VALUE, Long.MIN_VALUE, Long.MIN_VALUE + 1,
                1_000_000_000_000_000_000L, -1_000_000_000_000_000_000L};
        for (long v : values) {
            StringBuilder sb = new StringBuilder("x:");
            JsonFormatUtils.appendNumber(sb, v);
            assertEquals("x:" + v, sb.toString(), "long " + v);
            assertEquals("x:" + ToChars.toChars(v), sb.toString());
        }
        // Appending after existing content must not disturb it or add separators.
        StringBuilder sb = new StringBuilder();
        JsonFormatUtils.appendNumber(sb, 42);
        JsonFormatUtils.appendNumber(sb, -7);
        assertEquals("42-7", sb.toString());
    }

    @Test
    void appendNumberUnsignedTreatsBitsAsUint64() {
        StringBuilder sb = new StringBuilder();
        JsonFormatUtils.appendNumberUnsigned(sb, -1L);
        assertEquals("18446744073709551615", sb.toString());

        sb.setLength(0);
        JsonFormatUtils.appendNumberUnsigned(sb, Long.MIN_VALUE);
        assertEquals("9223372036854775808", sb.toString());

        sb.setLength(0);
        JsonFormatUtils.appendNumberUnsigned(sb, 0L);
        assertEquals("0", sb.toString());

        sb.setLength(0);
        JsonFormatUtils.appendNumberUnsigned(sb, 12345L);
        assertEquals("12345", sb.toString());

        for (long bits : new long[]{Long.MAX_VALUE, Long.MIN_VALUE, -1L, 0L, 1L, -2L}) {
            assertEquals(Long.toUnsignedString(bits), unsigned(bits));
        }
    }

    private static String unsigned(long bits) {
        StringBuilder sb = new StringBuilder();
        JsonFormatUtils.appendNumberUnsigned(sb, bits);
        return sb.toString();
    }

    @Test
    void appendNumberDoubleMatchesCanonicalJava() {
        double[] values = {0.0, -0.0, 1.0, -1.0, 3.5, -0.5, 0.5, 1.2345678901234567,
                1e-3, 1e-4, 1e6, 1e7, 1e23, Double.MIN_VALUE, Double.MAX_VALUE,
                0.1, 100.0, -42.0};
        for (double v : values) {
            StringBuilder sb = new StringBuilder();
            JsonFormatUtils.appendNumber(sb, v);
            assertEquals(ToChars.toChars(v), sb.toString(), "double " + v);
            assertEquals(String.valueOf(v), sb.toString());
        }
    }

    @Test
    void appendNumberDoubleIntegralValuesKeepDotZero() {
        StringBuilder sb = new StringBuilder();
        JsonFormatUtils.appendNumber(sb, 3.0);
        assertEquals("3.0", sb.toString());
        sb.setLength(0);
        JsonFormatUtils.appendNumber(sb, -0.0);
        assertEquals("-0.0", sb.toString());
    }

    @Test
    void appendNumberDoubleRejectsNonFinite() {
        StringBuilder sb = new StringBuilder();
        assertThrows(IllegalArgumentException.class,
                () -> JsonFormatUtils.appendNumber(sb, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> JsonFormatUtils.appendNumber(sb, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> JsonFormatUtils.appendNumber(sb, Double.NEGATIVE_INFINITY));
        assertEquals("", sb.toString(), "failed appends must not partially write");
    }

    // ------------------------------------------------------------------ escaping

    /** Independent reference escaper used to validate the production writers. */
    private static String referenceEscape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    @Test
    void escapeStringCoversSpecialsAndUnicode() {
        String[] inputs = {
                "",
                "plain",
                "a\"b",
                "a\\b",
                "tab\tnewline\nreturn\r",
                "backspace\u0008formfeed\u000c",
                "\u0000\u0001\u001f",
                "café\u00e9",
                "euro\u20ac",
                "emoji \uD83D\uDE00 pair",
                "quote\"and\\slash",
        };
        for (String in : inputs) {
            assertEquals(referenceEscape(in), JsonFormatUtils.escapeString(in), "escape " + in);
        }
    }

    @Test
    void escapeStringRejectsNull() {
        assertThrows(NullPointerException.class, () -> JsonFormatUtils.escapeString(null));
        assertThrows(NullPointerException.class,
                () -> JsonFormatUtils.writeStringEscaped(new StringBuilder(), null));
        assertThrows(NullPointerException.class,
                () -> JsonFormatUtils.writeStringEscapedScalar(new StringBuilder(), null));
        assertThrows(NullPointerException.class,
                () -> JsonFormatUtils.writeStringEscapedSimd(new StringBuilder(), null));
        assertThrows(NullPointerException.class,
                () -> JsonFormatUtils.appendEscapedContent(new StringBuilder(), null));
    }

    @Test
    void appendEscapeMatchesReference() {
        // appendEscape is only invoked for characters that require escaping: the C0 controls,
        // '"' and '\\'. Every other character is copied verbatim by the writers.
        for (char c = 0; c < 0x20; c++) {
            assertEscape(c);
        }
        assertEscape('"');
        assertEscape('\\');
        // The named short escapes must map to their canonical two-character forms.
        assertEquals("\\b", escapeOnly('\b'));
        assertEquals("\\f", escapeOnly('\f'));
        assertEquals("\\n", escapeOnly('\n'));
        assertEquals("\\r", escapeOnly('\r'));
        assertEquals("\\t", escapeOnly('\t'));
        assertEquals("\\\"", escapeOnly('"'));
        assertEquals("\\\\", escapeOnly('\\'));
    }

    private static String escapeOnly(char c) {
        StringBuilder sb = new StringBuilder();
        JsonFormatUtils.appendEscape(sb, c);
        return sb.toString();
    }

    private static void assertEscape(char c) {
        String expected = referenceEscape(String.valueOf(c));
        assertEquals(expected.substring(1, expected.length() - 1), escapeOnly(c),
                "appendEscape 0x" + Integer.toHexString(c));
    }

    @Test
    void scalarAndSimdEscapersAgree() {
        String[] samples = {
                "",
                "a",
                "\"",
                "\\",
                "\n",
                "ab\"cd\\ef",
                "x".repeat(SIMD_LEN - 1),
                "y".repeat(SIMD_LEN),
                "z".repeat(SIMD_LEN + 1),
                ("a\"b\\c\u0001").repeat(SIMD_LEN),
                "café \u20ac \uD83D\uDE00 " + "q".repeat(SIMD_LEN * 2),
        };
        for (String s : samples) {
            StringBuilder scalar = new StringBuilder();
            JsonFormatUtils.writeStringEscapedScalar(scalar, s);

            StringBuilder simd = new StringBuilder();
            JsonFormatUtils.writeStringEscapedSimd(simd, s);

            StringBuilder delegated = new StringBuilder();
            JsonFormatUtils.writeStringEscaped(delegated, s);

            StringBuilder content = new StringBuilder();
            JsonFormatUtils.appendEscapedContent(content, s);

            assertEquals(scalar.toString(), simd.toString(), "scalar/simd disagree: " + s.length());
            assertEquals(simd.toString(), delegated.toString(), "delegation wrong");
            assertEquals(referenceEscape(s), simd.toString(), "simd vs reference");
            assertEquals(referenceEscape(s).substring(1, referenceEscape(s).length() - 1),
                    content.toString(), "content vs reference");
        }
    }

    @Test
    void scalarAndSimdEscapersAgreeAcrossLengthsAndAlphabets() {
        char[] alphabet = {'a', '"', '\\', '\n', '\t', '\u0000', '\u001f', 'é', '\u20ac',
                '\uD83D', '\uDE00', 'x'};
        Random random = new Random(20250925L);
        for (int len = 0; len <= SIMD_LEN * 3 + 3; len++) {
            // Reference-cycled string of the requested length.
            StringBuilder sb = new StringBuilder(len);
            for (int i = 0; i < len; i++) {
                sb.append(alphabet[i % alphabet.length]);
            }
            checkEscapers(sb.toString(), "len=" + len);

            // Random string of the requested length.
            StringBuilder rnd = new StringBuilder(len);
            for (int i = 0; i < len; i++) {
                rnd.append(alphabet[random.nextInt(alphabet.length)]);
            }
            checkEscapers(rnd.toString(), "random len=" + len);
        }
        // A few long random strings that straddle many vector blocks.
        for (int t = 0; t < 50; t++) {
            int len = SIMD_LEN * 2 + random.nextInt(500);
            StringBuilder rnd = new StringBuilder(len);
            for (int i = 0; i < len; i++) {
                rnd.append(alphabet[random.nextInt(alphabet.length)]);
            }
            checkEscapers(rnd.toString(), "long random t=" + t);
        }
    }

    private static void checkEscapers(String s, String label) {
        StringBuilder scalar = new StringBuilder();
        JsonFormatUtils.writeStringEscapedScalar(scalar, s);
        StringBuilder simd = new StringBuilder();
        JsonFormatUtils.writeStringEscapedSimd(simd, s);
        assertEquals(scalar.toString(), simd.toString(), label);
        assertEquals(referenceEscape(s), simd.toString(), label + " vs reference");
    }

    @Test
    void unpairedSurrogateIsCopiedVerbatim() {
        // Both writers should copy a lone surrogate unchanged (it is >= 0x20 and not a
        // quote/backslash), matching the "copy unescaped Unicode verbatim" contract.
        String s = "a\uD83Db";
        assertEquals("\"a\uD83Db\"", JsonFormatUtils.escapeString(s));
        StringBuilder scalar = new StringBuilder();
        JsonFormatUtils.writeStringEscapedScalar(scalar, s);
        StringBuilder simd = new StringBuilder();
        JsonFormatUtils.writeStringEscapedSimd(simd, s);
        assertEquals(scalar.toString(), simd.toString());
    }

    // ------------------------------------------------------------------ trim

    @Test
    void trimRemovesOnlyJsonWhitespace() {
        assertEquals("", JsonFormatUtils.trim(""));
        assertEquals("", JsonFormatUtils.trim("    "));
        assertEquals("", JsonFormatUtils.trim("\t\n\r "));
        assertEquals("a", JsonFormatUtils.trim("a"));
        assertEquals("a", JsonFormatUtils.trim("  a  "));
        assertEquals("a b", JsonFormatUtils.trim("\t\n a b \r\n"));
        assertEquals("{\"a\":1}", JsonFormatUtils.trim(" \r\n\t{\"a\":1}\n "));
        // Non-JSON whitespace is not trimmed.
        assertEquals("\fhi\f", JsonFormatUtils.trim("\fhi\f"));
        assertEquals("\u000bhi", JsonFormatUtils.trim("\u000bhi"));
        // Interior whitespace of every kind is preserved.
        assertEquals("a\t\r\n b", JsonFormatUtils.trim(" a\t\r\n b "));
    }
}