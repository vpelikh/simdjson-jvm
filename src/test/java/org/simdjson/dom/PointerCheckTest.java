package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Port of {@code c++/tests/dom/pointercheck.cpp}: RFC 6901 JSON pointer navigation.
 *
 * <p>Includes the RFC 6901 worked example (keys {@code "a/b"}, {@code "c%d"}, {@code "m~n"}, ...),
 * the object-vs-array index disambiguation described in upstream simdjson issue 1142, the
 * value-used-as-path regression from upstream simdjson issue 2154, and a document with
 * escaped/awkward keys. Expected values are derived by navigating the same document directly (or
 * from the exactly-documented RFC example), so the tests do not depend on brittle Java string
 * escaping.
 */
class PointerCheckTest {

    /** The RFC 6901 section 5 example. */
    private static final String RFC_JSON =
            "{\"foo\":[\"bar\",\"baz\"],\"\":0,\"a/b\":1,\"c%d\":2,\"e^f\":3,\"g|h\":4,"
                    + "\"i\\\\j\":5,\"k\\\"l\":6,\" \":7,\"m~n\":8}";

    /** A document whose keys include a leading slash, a tilde and escaped quotes. */
    private static final String ESCAPED_KEYS_JSON =
            "{\"/~01abc\":[0,{\"\\\\\\\" 0\":[\"value0\",\"value1\"]}],"
                    + "\"0\":\"0 ok\",\"01\":\"01 ok\",\"\":\"empty ok\",\"arr\":[]}";

    private static String minify(String json) {
        try (DomParser parser = new DomParser()) {
            return parser.parse(json).minify();
        }
    }

    private static String minifyAtPointer(String json, String pointer) {
        try (DomParser parser = new DomParser()) {
            return parser.parse(json).atPointer(pointer).minify();
        }
    }

    private static ErrorCode errorAtPointer(String json, String pointer) {
        try (DomParser parser = new DomParser()) {
            return assertThrows(SimdjsonError.class,
                    () -> parser.parse(json).atPointer(pointer)).error();
        }
    }

    // -------------------------------------------------------- RFC 6901 examples

    @Test
    void rfc6901Examples() {
        assertEquals("[\"bar\",\"baz\"]", minifyAtPointer(RFC_JSON, "/foo"));
        assertEquals("\"bar\"", minifyAtPointer(RFC_JSON, "/foo/0"));
        assertEquals("0", minifyAtPointer(RFC_JSON, "/"));
        assertEquals("1", minifyAtPointer(RFC_JSON, "/a~1b"));
        assertEquals("2", minifyAtPointer(RFC_JSON, "/c%d"));
        assertEquals("3", minifyAtPointer(RFC_JSON, "/e^f"));
        assertEquals("4", minifyAtPointer(RFC_JSON, "/g|h"));
        assertEquals("5", minifyAtPointer(RFC_JSON, "/i\\j"));
        assertEquals("6", minifyAtPointer(RFC_JSON, "/k\"l"));
        assertEquals("7", minifyAtPointer(RFC_JSON, "/ "));
        assertEquals("8", minifyAtPointer(RFC_JSON, "/m~0n"));
        // The empty pointer returns the whole document.
        assertEquals(minify(RFC_JSON), minifyAtPointer(RFC_JSON, ""));
    }

    // -------------------------------------------------------- escaped-key document

    @Test
    void escapedKeyDocument() {
        // Derive the expected subtrees by direct navigation (avoids escaping the keys twice).
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(ESCAPED_KEYS_JSON);
            DomElement list = root.atKey("/~01abc");

            assertEquals(list.minify(), minifyAtPointer(ESCAPED_KEYS_JSON, "/~1~001abc"));
            assertEquals(list.at(1).minify(), minifyAtPointer(ESCAPED_KEYS_JSON, "/~1~001abc/1"));
            DomObject innerObject = list.at(1).getObject();
            KeyValuePair innerField = innerObject.iterator().next();
            DomElement deeply = innerField.value();
            String deepPointer = "/~1~001abc/1/" + escapePointerToken(innerField.key());
            assertEquals(deeply.minify(), minifyAtPointer(ESCAPED_KEYS_JSON, deepPointer));
            assertEquals(deeply.at(0).minify(), minifyAtPointer(ESCAPED_KEYS_JSON, deepPointer + "/0"));
            assertEquals(deeply.at(1).minify(), minifyAtPointer(ESCAPED_KEYS_JSON, deepPointer + "/1"));

            assertEquals("[]", minifyAtPointer(ESCAPED_KEYS_JSON, "/arr"));
            assertEquals("\"0 ok\"", minifyAtPointer(ESCAPED_KEYS_JSON, "/0"));
            assertEquals("\"01 ok\"", minifyAtPointer(ESCAPED_KEYS_JSON, "/01"));
        }
    }

    /** RFC 6901 token escaping: {@code ~} to {@code ~0} and {@code /} to {@code ~1}. */
    private static String escapePointerToken(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }

    @Test
    void escapedKeyDocumentErrors() {
        assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS, errorAtPointer(ESCAPED_KEYS_JSON, "/arr/0"));
        assertEquals(ErrorCode.INVALID_JSON_POINTER, errorAtPointer(ESCAPED_KEYS_JSON, "~1~001abc"));
        // "/~01abc" is the literal key (not the escaped form): must not match the decoded key.
        assertEquals(ErrorCode.NO_SUCH_FIELD, errorAtPointer(ESCAPED_KEYS_JSON, "/~01abc"));
        // Leading zero in an array index is invalid.
        assertEquals(ErrorCode.INVALID_JSON_POINTER,
                errorAtPointer(ESCAPED_KEYS_JSON, "/~1~001abc/01"));
        // Empty index to an array is invalid.
        assertEquals(ErrorCode.INVALID_JSON_POINTER,
                errorAtPointer(ESCAPED_KEYS_JSON, "/~1~001abc/"));
        // Overflowed array index.
        assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                errorAtPointer(ESCAPED_KEYS_JSON, "/~1~001abc/18446744073709551616"));
        // The "-" end index is always out of bounds.
        assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                errorAtPointer(ESCAPED_KEYS_JSON, "/~1~001abc/-"));
    }

    // ------------------------------- empty pointer on nested values (upstream issue 1142)

    @Test
    void emptyPointerOnNestedValues() {
        String json = "[1,2,{\"1\":\"bla\"}]";
        assertEquals("1", minifyAtPointer(json, "/0"));
        assertEquals("2", minifyAtPointer(json, "/1"));
        assertEquals("{\"1\":\"bla\"}", minifyAtPointer(json, "/2"));
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(json);
            assertEquals("bla", root.at(2).atPointer("/1").getString());
            assertEquals("1", root.at(0).atPointer("").minify());
        }
        try (DomParser parser = new DomParser()) {
            assertEquals("\"just a string\"", parser.parse("\"just a string\"").atPointer("").minify());
            assertEquals("[]", parser.parse("[]").atPointer("").minify());
        }
    }

    // ------------------------------- value mistaken for a path (upstream issue 2154)

    @Test
    void valueUsedAsPathIsNoSuchField() {
        String json = "{\"obj\":{\"s\":\"42\",\"n\":42,\"f\":4.2}}";
        assertEquals("\"42\"", minifyAtPointer(json, "/obj/s"));
        assertEquals("42", minifyAtPointer(json, "/obj/n"));
        assertEquals("4.2", minifyAtPointer(json, "/obj/f"));
        assertEquals(ErrorCode.NO_SUCH_FIELD, errorAtPointer(json, "/obj/X/42"));
        assertEquals(ErrorCode.NO_SUCH_FIELD, errorAtPointer(json, "/obj/s/42"));
        assertEquals(ErrorCode.NO_SUCH_FIELD, errorAtPointer(json, "/obj/n/42"));
        assertEquals(ErrorCode.NO_SUCH_FIELD, errorAtPointer(json, "/obj/f/4.2"));
        assertEquals(ErrorCode.INVALID_JSON_POINTER, errorAtPointer(json, "/obj/f/4~"));
        assertEquals(ErrorCode.INVALID_JSON_POINTER, errorAtPointer(json, "/obj/f/~"));
        assertEquals(ErrorCode.NO_SUCH_FIELD, errorAtPointer(json, "/obj/f/~1"));
    }

    // ------------------------------------------------------------ modern support

    @Test
    void nestedPointersOnObjectsAndArrays() {
        String json = "{\"key\":\"value\",\"array\":[0,1,2]}";
        assertEquals("\"value\"", minifyAtPointer(json, "/key"));
        assertEquals("0", minifyAtPointer(json, "/array/0"));
        assertEquals("2", minifyAtPointer(json, "/array/2"));
        assertEquals(ErrorCode.NO_SUCH_FIELD, errorAtPointer(json, "/no_such_key"));
        assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS, errorAtPointer(json, "/array/9"));
        assertEquals(ErrorCode.INCORRECT_TYPE, errorAtPointer(json, "/array/not_a_num"));
        assertEquals(ErrorCode.INVALID_JSON_POINTER, errorAtPointer(json, "/array/"));
    }
}