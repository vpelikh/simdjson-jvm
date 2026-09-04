package org.simdjson.internal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the {@code constevalutil.h} port (issue #6): the escape tables must match the C++ values
 * and the scalar escaper must agree with the runtime SIMD writer.
 */
class ConstevalUtilsTest {

    @Test
    void quotableCharacterTableMatchesCppValues() {
        boolean[] t = ConstevalUtils.JSON_QUOTABLE_CHARACTER;
        assertEquals(256, t.length);
        // control characters 0x00..0x1F
        for (int i = 0; i < 0x20; i++) {
            assertTrue(t[i], "byte " + i + " must be quotable");
        }
        // quote and backslash
        assertTrue(t['"']);
        assertTrue(t['\\']);
        // a sample of ordinary characters must not be quotable
        for (char c : new char[] {'a', 'z', 'A', 'Z', '0', '9', ' ', '~', '/', '{', '}', ':'}) {
            assertFalse(t[c], "char " + c + " must not be quotable");
        }
        // 0x7F (DEL) and above are not quotable in the C++ table
        assertFalse(t[0x7F]);
        assertFalse(t[0xFF]);
    }

    @Test
    void controlCharsTableMatchesCppValues() {
        String[] t = ConstevalUtils.CONTROL_CHARS;
        assertEquals(32, t.length);
        assertEquals("\\u0000", t[0x00]);
        assertEquals("\\b", t[0x08]);
        assertEquals("\\t", t[0x09]);
        assertEquals("\\n", t[0x0A]);
        assertEquals("\\u000b", t[0x0B]);
        assertEquals("\\f", t[0x0C]);
        assertEquals("\\r", t[0x0D]);
        assertEquals("\\u000e", t[0x0E]);
        assertEquals("\\u001f", t[0x1F]);
    }

    @Test
    void stringNeedsQuoting() {
        assertFalse(ConstevalUtils.stringNeedsQuoting("plain ascii"));
        assertTrue(ConstevalUtils.stringNeedsQuoting("has \"quote\""));
        assertTrue(ConstevalUtils.stringNeedsQuoting("has \\ backslash"));
        assertTrue(ConstevalUtils.stringNeedsQuoting("line\nbreak"));
        assertTrue(ConstevalUtils.stringNeedsQuoting(String.valueOf((char) 0x01)));
        assertTrue(ConstevalUtils.stringNeedsQuoting('"'));
        assertFalse(ConstevalUtils.stringNeedsQuoting('x'));
    }

    @Test
    void quotedEscapedMatchesRuntimeWriter() {
        String[] samples = {
                "",
                "plain",
                "quote \" here",
                "backslash \\ here",
                "tab\tnewline\ncarriage\rformfeed\fbackspace\b",
                "\u0000\u0001\u001f",
                "unicode \u00e9 \u4e2d\u6587 \ud83d\ude00",
                "mixed \"\\\t abc\u0007",
        };
        for (String s : samples) {
            assertEquals(JsonFormatUtils.escapeString(s), ConstevalUtils.toQuotedEscaped(s),
                    "escape mismatch for: " + s);
        }
    }

    @Test
    void quotedEscapedExactOutput() {
        assertEquals("\"a\\\"b\"", ConstevalUtils.toQuotedEscaped("a\"b"));
        assertEquals("\"a\\\\b\"", ConstevalUtils.toQuotedEscaped("a\\b"));
        assertEquals("\"\\b\\t\\n\\f\\r\"", ConstevalUtils.toQuotedEscaped("\b\t\n\f\r"));
        assertEquals("\"\\u0000\\u0001\"", ConstevalUtils.toQuotedEscaped("\u0000\u0001"));
    }

    @Test
    void fixedStringAnalogue() {
        ConstevalUtils.FixedString fs = new ConstevalUtils.FixedString("hello");
        assertEquals("hello", fs.view());
        assertEquals("hello", fs.value());
        // C++ size() counts the terminating null
        assertEquals(6, fs.size());
        assertEquals('h', fs.charAt(0));
        assertEquals(new ConstevalUtils.FixedString("hello"), fs);
        assertArrayEquals(new String[] {"a", "b"},
                new String[] {new ConstevalUtils.FixedString("a").view(),
                        new ConstevalUtils.FixedString("b").view()});
    }
}