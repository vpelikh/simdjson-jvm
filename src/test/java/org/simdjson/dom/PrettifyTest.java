package org.simdjson.dom;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the {@code prettify} path (the C++ {@code pretty_formatter}) added alongside the
 * minified {@code DomSerialization.serialize} path (issue #13).
 *
 * <p>The expected text mirrors the C++ {@code dom/serialization.h} documented examples: a newline
 * after every value, four spaces of indentation per nesting level, and a space after each key.
 */
class PrettifyTest {

    private static String prettify(String json) {
        try (DomParser parser = new DomParser()) {
            DomElement e = parser.parse(json.getBytes(StandardCharsets.UTF_8));
            return e.prettify();
        }
    }

    @Test
    void arrayMatchesCppDocumentedExample() {
        // C++ dom/serialization.h prettify() example for "   [ 1 , 2 , 3 ] ".
        String expected = "[\n"
                + "    1,\n"
                + "    2,\n"
                + "    3\n"
                + "]\n";
        assertEquals(expected, prettify("[ 1 , 2 , 3 ]"));
    }

    @Test
    void nestedObjectAndArray() {
        String expected = "{\n"
                + "    \"a\": 1,\n"
                + "    \"b\": [\n"
                + "        2,\n"
                + "        3\n"
                + "    ],\n"
                + "    \"c\": \"x\"\n"
                + "}\n";
        assertEquals(expected, prettify("{\"a\":1,\"b\":[2,3],\"c\":\"x\"}"));
    }

    @Test
    void emptyContainersStayCompact() {
        assertEquals("[]\n", prettify("[]"));
        assertEquals("{}\n", prettify("{}"));
    }

    @Test
    void scalars() {
        assertEquals("5\n", prettify("5"));
        assertEquals("\"hi\"\n", prettify("\"hi\""));
        assertEquals("true\n", prettify("true"));
        assertEquals("null\n", prettify("null"));
    }

    @Test
    void prettifyIsValidJsonAndRoundTrips() {
        String json = "{\"a\":[1,2,{\"b\":\"x\"}],\"c\":{}}";
        String pretty = prettify(json);
        try (DomParser parser = new DomParser()) {
            DomElement reparsed = parser.parse(pretty.getBytes(StandardCharsets.UTF_8));
            assertEquals(json, reparsed.toJsonString());
        }
    }

    @Test
    void elementPrettifyMatchesDomSerialization() {
        try (DomParser parser = new DomParser()) {
            DomElement obj = parser.parse("{\"a\":[1,2],\"b\":true}".getBytes(StandardCharsets.UTF_8));
            assertEquals(obj.prettify(), DomSerialization.prettify(obj));
        }
    }

    @Test
    void arrayAndObjectOverloadsAreValidJsonAndRoundTrip() {
        // Since upstream PR #2961 the append(object)/append(array) overloads print the container
        // exactly like the element holding it; beyond round-tripping we pin the exact text in
        // prettifyArrayAndObjectMatchTheHoldingElement, so here only the validity is asserted.
        String objJson = "{\"a\":[1,2],\"b\":true}";
        try (DomParser parser = new DomParser()) {
            DomElement obj = parser.parse(objJson.getBytes(StandardCharsets.UTF_8));
            String viaObject = DomSerialization.prettify(obj.getObject());
            DomElement reparsed = parser.parse(viaObject.getBytes(StandardCharsets.UTF_8));
            assertEquals(objJson, reparsed.toJsonString());
        }
        String arrJson = "[1,{\"a\":2}]";
        try (DomParser parser = new DomParser()) {
            DomElement arr = parser.parse(arrJson.getBytes(StandardCharsets.UTF_8));
            String viaArray = DomSerialization.prettify(arr.getArray());
            DomElement reparsed = parser.parse(viaArray.getBytes(StandardCharsets.UTF_8));
            assertEquals(arrJson, reparsed.toJsonString());
        }
    }

    /**
     * Mirror of the C++ {@code prettify_array_and_object} (basictests.cpp, upstream PR #2961):
     * an array or object prints like the element holding it. Before the fix the
     * {@code append(array)}/{@code append(object)} overloads printed their children through
     * {@code append(element)}, one trailing newline each, so {@code prettify()} of an array or
     * object was garbled ("[1\n,[...").
     */
    @Test
    void prettifyArrayAndObjectMatchTheHoldingElement() {
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse("[1,[2,3],{\"k\":{\"l\":[]}}]".getBytes(StandardCharsets.UTF_8));
            DomArray array = doc.getArray();
            assertEquals(doc.prettify(), DomSerialization.prettify(array));
            assertEquals(doc.toJsonString(), DomSerialization.serialize(array));

            DomElement third = array.at(2);
            DomObject object = third.getObject();
            assertEquals(third.prettify(), DomSerialization.prettify(object));
            assertEquals("{\"k\":{\"l\":[]}}", DomSerialization.serialize(object));
        }
    }

    /**
     * Mirror of the C++ {@code prettify_deep_nesting} (basictests.cpp, upstream PR #2961): past
     * 16 levels the printer recurses; the indentation must keep growing. Before the fix the
     * recursive call restarted at depth 0, so the indentation reset every 16 levels (a 70-level
     * array printed ... 52 56 60 4 8 ...), the first nested bracket landed on the same line as
     * its parent, and every recursion added a stray newline.
     */
    @Test
    void prettifyDeepNestingKeepsIndentation() {
        for (int levels : new int[]{5, 40}) {
            // levels objects, each holding an array: {"a":[{"a":[...1...]}]}
            StringBuilder json = new StringBuilder();
            StringBuilder expected = new StringBuilder();
            for (int i = 0; i < levels; i++) {
                json.append("{\"a\":[");
                expected.append(" ".repeat(8 * i)).append("{\n");
                expected.append(" ".repeat(8 * i + 4)).append("\"a\": [\n");
            }
            json.append('1');
            expected.append(" ".repeat(8 * levels)).append("1\n");
            for (int i = levels; i-- > 0;) {
                json.append("]}");
                expected.append(" ".repeat(8 * i + 4)).append("]\n");
                expected.append(" ".repeat(8 * i)).append("}\n");
            }
            String actual = prettify(json.toString());
            assertEquals(expected.toString(), actual, levels + " levels of nesting");
        }
    }

    @Test
    void prettyOutputIsLongerThanMinifiedForNestedData() {
        String json = "{\"a\":[1,2,3],\"b\":\"x\"}";
        String pretty = prettify(json);
        try (DomParser parser = new DomParser()) {
            DomElement e = parser.parse(json.getBytes(StandardCharsets.UTF_8));
            assertTrue(pretty.length() > e.toJsonString().length());
        }
    }
}