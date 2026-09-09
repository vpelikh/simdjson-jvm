package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.Simdjson;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandField;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Port of {@code c++/tests/dom/readme_examples.cpp}: the documented README/basics recipes as
 * runnable assertions.
 *
 * <p>Each method mirrors a named example in the C++ file (DOM navigation, wildcard JSONPath,
 * on-demand unescaped keys, array/object iteration, minify, UTF-8 validation, JSONPath with the
 * {@code $} root). They are the "does the documented API actually do what the README claims"
 * smoke tests.
 */
class ReadmeExamplesTest {

    private static final String CARS_JSON = """
            [ { "make": "Toyota", "model": "Camry",  "year": 2018, "tire_pressure": [ 40.1, 39.9, 37.7, 40.4 ] },
              { "make": "Kia",    "model": "Soul",   "year": 2012, "tire_pressure": [ 30.1, 31.0, 28.6, 28.7 ] },
              { "make": "Toyota", "model": "Tercel", "year": 1999, "tire_pressure": [ 29.8, 30.0, 30.2, 30.5 ] } ]
            """;

    // ---------------------------------------------------------- basics / treewalk

    @Test
    void basicsParseAndSerialize() {
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse("[1,2,3]");
            assertEquals("[1,2,3]", doc.minify());
        }
    }

    @Test
    void basicsDomNavigation() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"str\":{\"123\":{\"abc\":3.14}}}");
            assertEquals(3.14, doc(root, "str", "123", "abc").getDouble());
        }

        try (DomParser parser = new DomParser()) {
            DomElement cars = parser.parse(CARS_JSON);
            List<String> makes = new ArrayList<>();
            List<Long> ages = new ArrayList<>();
            double totalPressure = 0;
            for (DomElement car : cars.getArray()) {
                makes.add(car.atKey("make").getString());
                long year = car.atKey("year").getInt64();
                ages.add(2020 - year);
                for (DomElement pressure : car.atKey("tire_pressure").getArray()) {
                    totalPressure += pressure.getDouble();
                }
            }
            assertEquals(List.of("Toyota", "Kia", "Toyota"), makes);
            assertEquals(List.of(2L, 8L, 21L), ages);
            assertEquals(40.1 + 39.9 + 37.7 + 40.4 + 30.1 + 31.0 + 28.6 + 28.7 + 29.8 + 30.0 + 30.2 + 30.5,
                    totalPressure, 1e-9);
        }
    }

    // -------------------------------------------------------- wildcard JSONPath

    @Test
    void wildcardFetchAllAddressFields() {
        String json = """
                {
                  "firstName": "John",
                  "lastName": "doe",
                  "age": 26,
                  "address": { "streetAddress": "naist street", "city": "Nara", "postalCode": "630-0192" },
                  "phoneNumbers": [
                    { "type": "iPhone", "numbers": ["0123-4567-8888", "0123-4567-8788"] },
                    { "type": "home", "numbers": ["0123-4567-8910"] }
                  ]
                }""";
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(json);

            List<String> addressFields = new ArrayList<>();
            for (DomElement value : root.atPathWithWildcard("$.address.*")) {
                addressFields.add(value.getString());
            }
            assertEquals(List.of("naist street", "Nara", "630-0192"), addressFields);

            List<String> numbers = new ArrayList<>();
            for (DomElement value : root.atPathWithWildcard("$.phoneNumbers[*].numbers[*]")) {
                numbers.add(value.getString());
            }
            assertEquals(List.of("0123-4567-8888", "0123-4567-8788", "0123-4567-8910"), numbers);
        }
    }

    // -------------------------------------------------------- on-demand tree walk

    @Test
    void onDemandRecursivePrint() {
        String json = "{\"a\":[1,true,\"x\",null,{\"b\":2.5}]}";
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(json);
            StringBuilder out = new StringBuilder();
            printOnDemand(doc, out);
            assertEquals("{\"a\":[1,true,\"x\",null,{\"b\":2.5}]}", out.toString());
        }
    }

    private static void printOnDemand(OnDemandDocument doc, StringBuilder out) {
        switch (doc.type()) {
            case ARRAY -> {
                out.append('[');
                boolean comma = false;
                for (var child : doc.getArray()) {
                    if (comma) {
                        out.append(',');
                    }
                    printValue(child, out);
                    comma = true;
                }
                out.append(']');
            }
            case OBJECT -> printObject(doc.getObject(), out);
            case STRING -> out.append('"').append(doc.getString()).append('"');
            case NUMBER -> out.append(doc.getNumber());
            case BOOLEAN -> out.append(doc.getBool());
            case NULL -> out.append("null");
            default -> out.append('?');
        }
    }

    private static void printValue(org.simdjson.ondemand.OnDemandValue value, StringBuilder out) {
        switch (value.type()) {
            case ARRAY -> {
                out.append('[');
                boolean comma = false;
                for (var child : value.getArray()) {
                    if (comma) {
                        out.append(',');
                    }
                    printValue(child, out);
                    comma = true;
                }
                out.append(']');
            }
            case OBJECT -> printObject(value.getObject(), out);
            case STRING -> out.append('"').append(value.getString()).append('"');
            case NUMBER -> out.append(value.getNumber());
            case BOOLEAN -> out.append(value.getBool());
            case NULL -> out.append("null");
            default -> out.append('?');
        }
    }

    private static void printObject(OnDemandObject obj, StringBuilder out) {
        out.append('{');
        boolean comma = false;
        for (OnDemandField field : obj) {
            if (comma) {
                out.append(',');
            }
            out.append('"').append(field.unescapedKey()).append("\":");
            printValue(field.value(), out);
            comma = true;
        }
        out.append('}');
    }

    // ------------------------------------------------------------ unescaped keys

    @Test
    void onDemandUnescapedKey() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandObject object = parser.iterate("{\"k\\u0065y\": 1}").getObject();
            for (OnDemandField field : object) {
                assertEquals("key", field.unescapedKey());
                assertEquals(1L, field.value().getInt64());
            }
        }
    }

    // --------------------------------------------------------------- minify/utf8

    @Test
    void standaloneMinify() {
        String someString = "[ 1, 2, 3, 4] ";
        byte[] bytes = someString.getBytes(StandardCharsets.UTF_8);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment src = MemorySegment.ofArray(bytes);
            MemorySegment dst = arena.allocate(bytes.length + 64L);
            long written = Simdjson.minify(src, bytes.length, dst);
            byte[] out = dst.asSlice(0, written).toArray(ValueLayout.JAVA_BYTE);
            assertEquals("[1,2,3,4]", new String(out, StandardCharsets.UTF_8));
        }
    }

    @Test
    void validateUtf8Helpers() {
        byte[] bytes = "[ 1, 2, 3, 4] ".getBytes(StandardCharsets.UTF_8);
        assertTrue(Simdjson.validateUtf8(MemorySegment.ofArray(bytes), bytes.length));
        assertTrue(Simdjson.validateUtf8(MemorySegment.ofArray(bytes)));
    }

    // ----------------------------------------------------------------- JSONPath

    @Test
    void jsonPathWithDollarRoot() {
        // Port of jsondollar(): "$[3].foo.a[1]" and "$.d.foo2.a.2".
        String json = "{ \"c\": {\"foo\": {\"a\": [10, 20, 30]}},"
                + " \"d\": {\"foo2\": {\"a\": [10, 20, 30]}}, \"e\": 120 }";
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(json);
            assertEquals(20L, root.atKey("c").atKey("foo").atKey("a").at(1).getInt64());
            assertEquals(30L, root.atKey("d").atKey("foo2").atKey("a").at(2).getInt64());

            // The at_path forms must resolve to the same values.
            assertEquals(20L, root.atPath("$.c.foo.a[1]").getInt64());
            assertEquals(30L, root.atPath("$.d.foo2.a.2").getInt64());
        }
    }

    @Test
    void jsonPathOnCarsArray() {
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse(CARS_JSON);
            assertEquals(39.9, doc.atPath("[0].tire_pressure[1]").getDouble());
            assertEquals(2018L, doc.atPath("[0].year").getInt64());
            assertEquals("Kia", doc.atPath("[1].make").getString());
        }
    }

    // ------------------------------------------------------------- ndjson basics

    @Test
    void parseManyIteratesDocuments() {
        String json = "{ \"foo\": 1 }\n{ \"foo\": 2 }\n{ \"foo\": 3 }";
        List<Long> seen = new ArrayList<>();
        try (DomParser parser = new DomParser();
             DomDocumentStream stream = parser.parseMany(json.getBytes(StandardCharsets.UTF_8))) {
            for (DomElement doc : stream) {
                seen.add(doc.atKey("foo").getInt64());
            }
        }
        assertEquals(List.of(1L, 2L, 3L), seen);
    }

    /** Follows a chain of keys, returning the final element. */
    private static DomElement doc(DomElement element, String... keys) {
        DomElement current = element;
        for (String key : keys) {
            current = current.atKey(key);
        }
        return current;
    }
}