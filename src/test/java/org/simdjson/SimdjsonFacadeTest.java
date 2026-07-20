package org.simdjson;

import org.junit.jupiter.api.Test;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the {@link Simdjson} facade: the public static minify and UTF-8 validation
 * entry points.
 */
class SimdjsonFacadeTest {

    @Test
    void minifyRemovesInsignificantWhitespace() {
        byte[] in = "{ \"a\" : [1, 2, 3] }".getBytes(StandardCharsets.UTF_8);
        byte[] written = minifyInto(seg(in), in.length);
        String minified = new String(written, StandardCharsets.UTF_8);
        assertEquals("{\"a\":[1,2,3]}", minified);
    }

    @Test
    void minifyWholeInput() {
        byte[] in = "{ \"a\" : \"x y z\" }".getBytes(StandardCharsets.UTF_8);
        assertEquals("{\"a\":\"x y z\"}", new String(minifyInto(seg(in), in.length), StandardCharsets.UTF_8));
    }

    @Test
    void minifyRejectsUnclosedString() {
        // A string that never closes is an error, mirroring the C++ minify returning
        // UNCLOSED_STRING (return quote ? UNCLOSED_STRING : SUCCESS).
        byte[] unclosed = "{\"a\":\"oops".getBytes(StandardCharsets.UTF_8);
        MemorySegment dst = MemorySegment.ofArray(new byte[unclosed.length + SimdjsonConstants.SIMDJSON_PADDING]);
        SimdjsonError err = assertThrows(SimdjsonError.class, () -> Simdjson.minify(seg(unclosed), unclosed.length, dst));
        assertEquals(ErrorCode.UNCLOSED_STRING, err.error());
    }

    @Test
    void validateUtf8AcceptsValidText() {
        byte[] json = "{\"café\":\"日本語\"}".getBytes(StandardCharsets.UTF_8);
        assertTrue(Simdjson.validateUtf8(seg(json)));
    }

    @Test
    void validateUtf8RejectsInvalidText() {
        // 0xFF is not a valid UTF-8 lead byte.
        byte[] invalid = {'{', '"', 'a', '"', ':', (byte) 0xFF, '}'};
        assertTrue(!Simdjson.validateUtf8(seg(invalid), invalid.length));
    }

    @Test
    void validateUtf8RejectsLoneSurrogate() {
        // CESU-8 encoding of a lone surrogate (U+D800) must be rejected, matching the
        // C++ validate_utf8 codepoint range check (0xd7ff < cp && cp < 0xe000).
        byte[] loneSurrogate = {(byte) 0xED, (byte) 0xA0, (byte) 0x80};
        assertTrue(!Simdjson.validateUtf8(seg(loneSurrogate), loneSurrogate.length));
        byte[] otherSurrogate = {(byte) 0xED, (byte) 0xBF, (byte) 0xBF}; // U+DFFF
        assertTrue(!Simdjson.validateUtf8(seg(otherSurrogate), otherSurrogate.length));
    }

    @Test
    void validateUtf8RejectsOverlongAndTruncated() {
        // Overlong 2-byte encoding of NUL (C0 80).
        byte[] overlong = {(byte) 0xC0, (byte) 0x80};
        assertTrue(!Simdjson.validateUtf8(seg(overlong), overlong.length));
        // Truncated 3-byte sequence.
        byte[] truncated = {(byte) 0xE4, (byte) 0xB8};
        assertTrue(!Simdjson.validateUtf8(seg(truncated), truncated.length));
        // Dangling continuation byte.
        byte[] loneCont = {(byte) 0x80};
        assertTrue(!Simdjson.validateUtf8(seg(loneCont), loneCont.length));
    }

    @Test
    void validateUtf8AcceptsValidMultiByte() {
        // A valid 4-byte sequence (emoji) and U+FFFD replacement char are accepted.
        byte[] emoji = "ok \uD83D\uDE00".getBytes(StandardCharsets.UTF_8);
        assertTrue(Simdjson.validateUtf8(seg(emoji), emoji.length));
        byte[] replacement = {(byte) 0xEF, (byte) 0xBF, (byte) 0xBD}; // U+FFFD
        assertTrue(Simdjson.validateUtf8(seg(replacement), replacement.length));
    }

    @Test
    void minifyWholeInputRoundtrip() {
        byte[] json = "[1,2]".getBytes(StandardCharsets.UTF_8);
        assertEquals("[1,2]", new String(minifyInto(seg(json), json.length), StandardCharsets.UTF_8));
    }

    private static MemorySegment seg(byte[] bytes) {
        return MemorySegment.ofArray(bytes);
    }

    private static byte[] minifyInto(MemorySegment in, long inLen) {
        MemorySegment dst = MemorySegment.ofArray(new byte[(int) inLen + SimdjsonConstants.SIMDJSON_PADDING]);
        long written = Simdjson.minify(in, inLen, dst);
        return dst.asSlice(0, written).toArray(ValueLayout.JAVA_BYTE);
    }
}