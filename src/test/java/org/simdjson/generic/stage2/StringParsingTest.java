package org.simdjson.generic.stage2;

import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link StringParsing#parseString} (escape + unicode decoding).
 */
class StringParsingTest {

    private MemorySegment padded(byte[] data) {
        MemorySegment seg = Arena.ofShared().allocate(data.length + 64);
        MemorySegment.copy(MemorySegment.ofArray(data), 0, seg, 0, data.length);
        return seg;
    }

    /** Decode the string body `src` (between quotes, so include the closing quote at the end) into a String. */
    private String parse(byte[] body) {
        // body includes the leading content after the opening quote, and we append a closing quote.
        byte[] withQuote = new byte[body.length + 1];
        System.arraycopy(body, 0, withQuote, 0, body.length);
        withQuote[body.length] = '"';
        MemorySegment src = padded(withQuote);
        MemorySegment dst = Arena.ofShared().allocate(withQuote.length + 64);
        long end = StringParsing.parseString(src, 0, dst, 0, false);
        assertTrue(end >= 0, "parseString should succeed");
        byte[] out = new byte[(int) end];
        MemorySegment.copy(dst, 0, MemorySegment.ofArray(out), 0, end);
        return new String(out, StandardCharsets.UTF_8);
    }

    private void assertParses(String expected, byte[] body) {
        assertEquals(expected, parse(body));
    }

    @Test
    void simpleStringNoEscapes() {
        assertParses("hello", "hello".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void simpleEscapes() {
        assertParses("a\"b", "a\\\"b".getBytes(StandardCharsets.UTF_8));      // \"
        assertParses("a\\b", "a\\\\b".getBytes(StandardCharsets.UTF_8));      // \\
        assertParses("a\nb", "a\\nb".getBytes(StandardCharsets.UTF_8));       // \n
        assertParses("a\tb", "a\\tb".getBytes(StandardCharsets.UTF_8));       // \t
        assertParses("a\rb", "a\\rb".getBytes(StandardCharsets.UTF_8));       // \r
        assertParses("a\bb", "a\\bb".getBytes(StandardCharsets.UTF_8));       // \b
        assertParses("a\fb", "a\\fb".getBytes(StandardCharsets.UTF_8));       // \f
        assertParses("a/b", "a\\/b".getBytes(StandardCharsets.UTF_8));        // \/
    }

    @Test
    void unicodeEscapes() {
        assertParses("A", "\\u0041".getBytes(StandardCharsets.UTF_8));        // ASCII
        assertParses("\u00e9", "\\u00e9".getBytes(StandardCharsets.UTF_8));    // BMP
        assertParses("\ud83d\ude00", "\\ud83d\\ude00".getBytes(StandardCharsets.UTF_8)); // surrogate pair
    }

    /**
     * Adjacent {@code \\uXXXX} escapes must decode correctly, including runs and a run that is not
     * multiple-of-two including a surrogate pair.
     */
    @Test
    void adjacentUnicodeEscapes() {
        assertParses("AB", "\\u0041\\u0042".getBytes(StandardCharsets.UTF_8));
        assertParses("ABC", "\\u0041\\u0042\\u0043".getBytes(StandardCharsets.UTF_8));
        assertParses("A\u00e9B", "\\u0041\\u00e9\\u0042".getBytes(StandardCharsets.UTF_8));
        // A surrogate pair immediately followed by another escape.
        assertParses("\ud83d\ude00C",
                "\\ud83d\\ude00\\u0043".getBytes(StandardCharsets.UTF_8));
        // A long adjacent run.
        assertParses("AAAAAAAA",
                "\\u0041\\u0041\\u0041\\u0041\\u0041\\u0041\\u0041\\u0041".getBytes(StandardCharsets.UTF_8));
        // Adjacent run terminated by an ordinary escape still works.
        assertParses("A\nB", "\\u0041\\n\\u0042".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void emptyString() {
        assertParses("", new byte[0]);
    }

    @Test
    void invalidEscapeReturnsFalse() {
        byte[] body = "a\\qb".getBytes(StandardCharsets.UTF_8);
        byte[] withQuote = new byte[body.length + 1];
        System.arraycopy(body, 0, withQuote, 0, body.length);
        withQuote[body.length] = '"';
        MemorySegment src = padded(withQuote);
        MemorySegment dst = Arena.ofShared().allocate(withQuote.length + 64);
        assertFalse(StringParsing.parseString(src, 0, dst, 0, false) >= 0);
    }

    @Test
    void unicodeHighSurrogateWithoutLowIsRejected() {
        // A high surrogate \ud800 with no following low surrogate: invalid (allowReplacement=false)
        byte[] body = new byte[]{'a', '\\', 'u', 'd', '8', '0', '0', 'x'};
        byte[] withQuote = new byte[body.length + 1];
        System.arraycopy(body, 0, withQuote, 0, body.length);
        withQuote[body.length] = '"';
        MemorySegment src = padded(withQuote);
        MemorySegment dst = Arena.ofShared().allocate(withQuote.length + 64);
        assertFalse(StringParsing.parseString(src, 0, dst, 0, false) >= 0);
    }

    @Test
    void vectorBackendHookDecodesString() {
        try (var p = new org.simdjson.vector.DomParserImpl(256, 8)) {
            byte[] body = "hi\\n\"".getBytes(StandardCharsets.UTF_8); // "hi\n" then closing quote
            MemorySegment src = padded(body);
            MemorySegment dst = Arena.ofShared().allocate(64 + 64);
            int end = p.parseString(src, 0, dst, 8, false);
            assertTrue(end > 0, "vector parseString should succeed");
            // Output written at dst offset 8: "hi\n" -> 3 bytes
            byte[] out = new byte[end - 8];
            MemorySegment.copy(dst, 8, MemorySegment.ofArray(out), 0, out.length);
            assertEquals("hi\n", new String(out, StandardCharsets.UTF_8));
        }
    }
}