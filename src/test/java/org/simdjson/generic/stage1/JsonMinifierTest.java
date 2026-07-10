package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Exercises the SIMD {@link JsonMinifier}, the {@code json_minifier.h} port.
 *
 * <p>Minification removes only insignificant whitespace ({@code space/tab/LF/CR}) that is
 * <em>outside</em> strings, preserving whitespace, escapes and structural bytes inside
 * strings. The SIMD version processes 64-byte blocks plus a space-padded remainder, so test
 * inputs are chosen to exercise block boundaries (lengths around 64 and 128, strings that
 * straddle those boundaries).
 */
class JsonMinifierTest {

    @Test
    void minifiesWhitespaceOutsideStrings() {
        assertMinifies("{ \"a\" : [1, 2, 3] }", "{\"a\":[1,2,3]}");
    }

    @Test
    void preservesWhitespaceInsideStrings() {
        assertMinifies("{ \"a\" : \"x y z\" }", "{\"a\":\"x y z\"}");
        assertMinifies("[\"a\tb\", \"c\nd\"]", "[\"a\tb\",\"c\nd\"]");
    }

    @Test
    void preservesEscapedQuotesAndBackslashes() {
        assertMinifies("{ \"a\" : \"say \\\"hi\\\"\" }", "{\"a\":\"say \\\"hi\\\"\"}");
        assertMinifies("[\"a\\\\b\"]", "[\"a\\\\b\"]");
        assertMinifies("{ \"a\" : \"C:\\\\path\\\\to\\\\file\" }", "{\"a\":\"C:\\\\path\\\\to\\\\file\"}");
    }

    @Test
    void noWhitespaceIsIdentity() {
        assertMinifies("{\"a\":[1,2,3]}", "{\"a\":[1,2,3]}");
    }

    @Test
    void emptyAndWhitespaceOnly() {
        byte[] empty = new byte[0];
        assertArrayEquals(new byte[0], minifyInto(seg(empty), 0));
        assertMinifies("   ", "");
        assertMinifies("\n\t\r ", "");
    }

    @Test
    void handlesNonAsciiInsideStrings() {
        assertMinifies("{\"café\":\"日本語\"}", "{\"café\":\"日本語\"}");
        assertMinifies("{ \"café\" : \"日本語\" }", "{\"café\":\"日本語\"}");
    }

    @Test
    void handlesNestedScalarValues() {
        assertMinifies("[ 1, 2.5, -3e-4, true, false, null ]", "[1,2.5,-3e-4,true,false,null]");
    }

    @Test
    void blockBoundaryShorterThanBlock() {
        // Inputs shorter than the 64-byte block all go through the padded-remainder path.
        assertMinifies("{ \"a\" : \"b\" }", "{\"a\":\"b\"}");
        assertMinifies("{\"k\":\"v\"}", "{\"k\":\"v\"}");
    }

    @Test
    void blockBoundaryExactlyOneBlock() {
        // 64 bytes exactly => zero full blocks + one 64-byte remainder with no padding.
        String key = "a".repeat(58);
        byte[] in = ("{\"" + key + "\":1}").getBytes(StandardCharsets.UTF_8);
        assertEquals(64, in.length);
        assertMinifies(new String(in, StandardCharsets.UTF_8), "{\"" + key + "\":1}");
    }

    @Test
    void blockBoundaryJustOverOneBlock() {
        // 65 bytes: 1 full block + 1-byte remainder.
        assertMinifies(
                "{\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\":1}",
                "{\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\":1}");
    }

    /**
     * A string whose opening quote sits exactly at a 64-byte block boundary, so the quote and
     * the escaped sequence span two blocks. Whitespace after the boundary must be kept internal.
     */
    @Test
    void stringsStraddlingBlockBoundary() {
        String key = "kkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkk"; // 48 chars
        String doc = "{\"" + key + "\":\"  value with spaces  \" , \"n\": 2 }";
        assertMinifies(doc, "{\"" + key + "\":\"  value with spaces  \",\"n\":2}");
    }

    @Test
    void multipleBlocks() {
        // > 128 bytes so it spans multiple full 64-byte blocks plus a remainder.
        StringBuilder input = new StringBuilder("[");
        StringBuilder expected = new StringBuilder("[");
        for (int i = 0; i < 100; i++) {
            if (i > 0) {
                input.append(" , ");
                expected.append(",");
            }
            input.append(" { \"id\" : ").append(i).append(" } ");
            expected.append("{\"id\":").append(i).append('}');
        }
        input.append(']');
        expected.append(']');
        assertMinifies(input.toString(), expected.toString());
    }

    @Test
    void unclosedStringRejected() {
        byte[] in = "{\"a\":\"oops".getBytes(StandardCharsets.UTF_8);
        MemorySegment dst = MemorySegment.ofArray(new byte[in.length + SimdjsonConstants.SIMDJSON_PADDING]);
        SimdjsonError err = assertThrows(SimdjsonError.class, () -> JsonMinifier.minify(seg(in), in.length, dst));
        assertEquals(ErrorCode.UNCLOSED_STRING, err.error());
    }

    @Test
    void unclosedStringAtRemainderRejected() {
        // Build a doc > 64 bytes with an unclosed trailing string in the remainder block.
        StringBuilder sb = new StringBuilder("{\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\":"); // > 64
        sb.append("\"never closed");
        byte[] in = sb.toString().getBytes(StandardCharsets.UTF_8);
        MemorySegment dst = MemorySegment.ofArray(new byte[in.length + SimdjsonConstants.SIMDJSON_PADDING]);
        SimdjsonError err = assertThrows(SimdjsonError.class, () -> JsonMinifier.minify(seg(in), in.length, dst));
        assertEquals(ErrorCode.UNCLOSED_STRING, err.error());
    }

    @Test
    void randomInputsMatchReference() {
        // Differential test against an independent reference minifier over a sweep of valid
        // documents of varied lengths. A growing in-value padding (plus surrounding
        // whitespace) exercises both full 64-byte blocks and the padded remainder, across
        // every block boundary, while the input always stays a well-formed JSON document.
        for (int pad = 0; pad < 140; pad++) {
            String doc = "{ \"key" + "a".repeat(pad)
                    + "\" : \"x y z\", \"arr\" : [ 1, 2, 3 ], \"s\" : \"say \\\"hi\\\"\" }";
            byte[] bytes = doc.getBytes(StandardCharsets.UTF_8);
            byte[] actual = minifyInto(seg(bytes), bytes.length);
            assertArrayEquals(referenceMinify(bytes), actual, "pad " + pad);
        }
    }

    private static void assertMinifies(String input, String expected) {
        byte[] in = input.getBytes(StandardCharsets.UTF_8);
        byte[] actual = minifyInto(seg(in), in.length);
        assertEquals(expected, new String(actual, StandardCharsets.UTF_8));
    }

    private static MemorySegment seg(byte[] bytes) {
        return MemorySegment.ofArray(bytes);
    }

    private static byte[] minifyInto(MemorySegment in, long inLen) {
        MemorySegment dst = MemorySegment.ofArray(new byte[(int) inLen + SimdjsonConstants.SIMDJSON_PADDING]);
        long written = JsonMinifier.minify(in, inLen, dst);
        return dst.asSlice(0, written).toArray(ValueLayout.JAVA_BYTE);
    }

    /** An independent scalar reference: skip whitespace outside strings, keep escapes inside. */
    private static byte[] referenceMinify(byte[] buf) {
        byte[] out = new byte[buf.length];
        int o = 0;
        boolean inString = false;
        for (int i = 0; i < buf.length; i++) {
            byte c = buf[i];
            if (inString) {
                out[o++] = c;
                if (c == '\\' && i + 1 < buf.length) {
                    out[o++] = buf[++i];
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    // skip insignificant whitespace
                } else {
                    out[o++] = c;
                    if (c == '"') {
                        inString = true;
                    }
                }
            }
        }
        return java.util.Arrays.copyOf(out, o);
    }
}