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
        // Faithful to C++: the append(object)/append(array) overloads keep the container
        // punctuation compact and format each value via append(element). We assert the result is
        // valid JSON that round-trips, rather than pinning the exact (upstream) whitespace.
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