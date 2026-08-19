package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link JsonConverter} and {@link TypeReference}: the reflection-based JSON-to-POJO
 * facade over the on-demand {@code StdDeserializer} machinery (issue #13).
 */
class JsonConverterTest {

    // ------------------------------------------------------------------ fixtures

    record Point(int x, int y) {
    }

    record Person(@JsonName("full_name") String name, int age, Optional<String> nickname) {
    }

    record Car(String make, String model, int year, List<Double> tirePressure) {
    }

    record Config(int size, @JsonIgnore String secret) {
    }

    record Scalars(
            boolean flag,
            int count,
            long big,
            float ratio,
            double precise,
            char letter,
            String text,
            Integer boxedInt,
            Double boxedDouble,
            Boolean boxedBool) {
    }

    enum Level {
        LOW, MEDIUM, HIGH
    }

    enum LowerCaseLevel {
        LOW, MEDIUM, HIGH
    }

    record Deep(Level level, List<Point> points, Map<String, Integer> labels) {
    }

    record WithEnums(Level level, List<Level> history, Map<String, Level> byName) {
    }

    record NestedPerson(String name, Point home, Optional<Point> work) {
    }

    record Node(String name, Optional<Node> next) {
    }

    /** A record with a byte component, now a supported narrow read. */
    record WithByte(byte tiny) {
    }

    /** A record with an interface component type the deserializer cannot resolve. */
    record WithRunnable(Runnable task) {
    }

    /** A classic mutable POJO with a no-arg constructor. */
    public static class Widget {
        public String name;
        public int count;
        public boolean active;
        @JsonName("tire_pressure")
        public List<Double> pressure;
        @JsonIgnore
        public String ignoredField = "untouched";

        public Widget() {
        }
    }

    // ------------------------------------------------------------------ scalars

    @Test
    void scalarRootTypes() {
        assertEquals(42, JsonConverter.fromJson("42", Integer.class));
        assertEquals(42L, JsonConverter.fromJson("42", Long.class));
        assertEquals(3.5, JsonConverter.fromJson("3.5", Double.class), 1e-12);
        assertEquals(3.5f, JsonConverter.fromJson("3.5", Float.class), 1e-6);
        assertEquals(true, JsonConverter.fromJson("true", Boolean.class));
        assertEquals("hello", JsonConverter.fromJson("\"hello\"", String.class));
        assertEquals('x', JsonConverter.fromJson("\"x\"", Character.class));
        assertEquals(Level.HIGH, JsonConverter.fromJson("\"HIGH\"", Level.class));
    }

    @Test
    void primitiveClassTokens() {
        assertEquals(7, JsonConverter.fromJson("7", int.class));
        assertEquals(9L, JsonConverter.fromJson("9", long.class));
        assertEquals(true, JsonConverter.fromJson("true", boolean.class));
        assertEquals('a', JsonConverter.fromJson("\"a\"", char.class));
    }

    @Test
    void recordWithAllScalarComponentTypes() {
        String json = "{"
                + "\"flag\":true,"
                + "\"count\":100000,"
                + "\"big\":9000000000,"
                + "\"ratio\":1.5,"
                + "\"precise\":2.25,"
                + "\"letter\":\"z\","
                + "\"text\":\"hi\","
                + "\"boxedInt\":5,"
                + "\"boxedDouble\":6.5,"
                + "\"boxedBool\":false"
                + "}";
        Scalars got = JsonConverter.fromJson(json, Scalars.class);
        assertEquals(new Scalars(true, 100000, 9000000000L, 1.5f, 2.25, 'z', "hi", 5, 6.5, false), got);
    }

    @Test
    void charMustBeSingleCharacter() {
        assertEquals(ErrorCode.INCORRECT_TYPE,
                assertThrows(SimdjsonError.class,
                        () -> JsonConverter.fromJson("\"ab\"", Character.class)).error());
    }

    @Test
    void byteAndShortAreSupported() {
        // byte/short are range-checked narrow reads, mirroring the C++ narrow-integer getters.
        assertEquals((byte) 100, JsonConverter.fromJson("100", Byte.class));
        assertEquals((short) 100, JsonConverter.fromJson("100", Short.class));
        assertEquals(ErrorCode.NUMBER_OUT_OF_RANGE,
                assertThrows(SimdjsonError.class,
                        () -> JsonConverter.fromJson("1000", Byte.class)).error());
    }

    @Test
    void unsupportedComponentTypeIsRejected() {
        // A byte component is now supported; a genuinely unsupported type (an interface) still
        // fails eagerly with a clear message.
        assertEquals((byte) 1, JsonConverter.fromJson("{\"tiny\":1}", WithByte.class).tiny());
        assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{}", WithRunnable.class));
    }

    // ------------------------------------------------------------------ records

    @Test
    void nestedRecordAndJsonName() {
        String json = "{\"full_name\":\"Ada\",\"age\":36,\"nickname\":\"the countess\"}";
        Person p = JsonConverter.fromJson(json, Person.class);
        assertEquals("Ada", p.name());
        assertEquals(36, p.age());
        assertEquals(Optional.of("the countess"), p.nickname());
    }

    @Test
    void nestedRecordAsComponent() {
        String json = "{\"name\":\"home\",\"home\":{\"x\":1,\"y\":2},\"work\":{\"x\":3,\"y\":4}}";
        NestedPerson p = JsonConverter.fromJson(json, NestedPerson.class);
        assertEquals(new Point(1, 2), p.home());
        assertEquals(Optional.of(new Point(3, 4)), p.work());
    }

    @Test
    void deeplyNestedRecord() {
        String json = "{\"level\":\"HIGH\",\"points\":[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}],"
                + "\"labels\":{\"a\":1,\"b\":2}}";
        Deep d = JsonConverter.fromJson(json, Deep.class);
        assertEquals(Level.HIGH, d.level());
        assertEquals(List.of(new Point(1, 2), new Point(3, 4)), d.points());
        assertEquals(Map.of("a", 1, "b", 2), d.labels());
    }

    @Test
    void selfReferentialRecordIsRejected() {
        // StdDeserializer deliberately rejects self-referential records (no plan can be built
        // without unbounded recursion); JsonConverter inherits that behavior unchanged.
        assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{\"name\":\"a\"}", Node.class));
    }

    // ------------------------------------------------------------------ collections

    @Test
    void listAndSetOfRecords() {
        String json = "[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}]";
        List<Point> list = JsonConverter.fromJson(json, new TypeReference<List<Point>>() {});
        assertEquals(List.of(new Point(1, 2), new Point(3, 4)), list);

        String withDup = "[{\"x\":1,\"y\":2},{\"x\":1,\"y\":2}]";
        Set<Point> set = JsonConverter.fromJson(withDup, new TypeReference<Set<Point>>() {});
        assertEquals(Set.of(new Point(1, 2)), set);
    }

    @Test
    void mapOfRecordsAndNestedGenerics() {
        String json = "{\"p1\":{\"x\":1,\"y\":2},\"p2\":{\"x\":3,\"y\":4}}";
        Map<String, Point> map = JsonConverter.fromJson(json, new TypeReference<Map<String, Point>>() {});
        assertEquals(Map.of("p1", new Point(1, 2), "p2", new Point(3, 4)), map);

        Map<String, List<Integer>> nested =
                JsonConverter.fromJson("{\"odds\":[1,3],\"evens\":[2,4]}",
                        new TypeReference<Map<String, List<Integer>>>() {});
        assertEquals(Map.of("odds", List.of(1, 3), "evens", List.of(2, 4)), nested);
    }

    @Test
    void mapInsertionOrderIsPreserved() {
        String json = "{\"z\":1,\"a\":2,\"m\":3}";
        Map<String, Integer> map = JsonConverter.fromJson(json, new TypeReference<Map<String, Integer>>() {});
        assertEquals(List.of("z", "a", "m"), List.copyOf(map.keySet()));
        assertEquals(LinkedHashMap.class, map.getClass());
    }

    @Test
    void optionalComponentAndElement() {
        assertEquals(Optional.empty(),
                JsonConverter.fromJson("null", new TypeReference<Optional<Integer>>() {}));
        assertEquals(Optional.of(5),
                JsonConverter.fromJson("5", new TypeReference<Optional<Integer>>() {}));
        assertEquals(Optional.of(new Point(1, 2)),
                JsonConverter.fromJson("{\"x\":1,\"y\":2}", new TypeReference<Optional<Point>>() {}));
    }

    // ------------------------------------------------------------------ enums

    @Test
    void enumsInsideAggregates() {
        String json = "{\"level\":\"LOW\",\"history\":[\"LOW\",\"HIGH\"],"
                + "\"byName\":{\"start\":\"MEDIUM\",\"end\":\"HIGH\"}}";
        WithEnums w = JsonConverter.fromJson(json, WithEnums.class);
        assertEquals(Level.LOW, w.level());
        assertEquals(List.of(Level.LOW, Level.HIGH), w.history());
        assertEquals(Map.of("start", Level.MEDIUM, "end", Level.HIGH), w.byName());
    }

    @Test
    void unknownEnumConstantIsIncorrectType() {
        assertEquals(ErrorCode.INCORRECT_TYPE,
                assertThrows(SimdjsonError.class,
                        () -> JsonConverter.fromJson("\"NOPE\"", Level.class)).error());
    }

    // ------------------------------------------------------------------ annotations

    @Test
    void jsonIgnoreComponentUsesDefaultAndIgnoresInput() {
        Config c = JsonConverter.fromJson("{\"size\":10,\"secret\":\"leaked\"}", Config.class);
        assertEquals(10, c.size());
        assertEquals(null, c.secret());
    }

    @Test
    void jsonIgnoreFieldKeepsDefault() {
        Widget w = JsonConverter.fromJson(
                "{\"name\":\"w\",\"count\":2,\"active\":true,\"tire_pressure\":[1.0,2.0],"
                        + "\"ignoredField\":\"hacked\"}",
                Widget.class);
        assertEquals("w", w.name);
        assertEquals(2, w.count);
        assertTrue(w.active);
        assertEquals(List.of(1.0, 2.0), w.pressure);
        assertEquals("untouched", w.ignoredField);
    }

    // ------------------------------------------------------------------ POJO

    @Test
    void pojoDeserialization() {
        Widget w = JsonConverter.fromJson(
                "{\"name\":\"gadget\",\"count\":3,\"active\":false,\"tire_pressure\":[40.1,39.9]}",
                Widget.class);
        assertEquals("gadget", w.name);
        assertEquals(3, w.count);
        assertFalse(w.active);
        assertEquals(List.of(40.1, 39.9), w.pressure);
    }

    // ------------------------------------------------------------------ missing / extra fields

    @Test
    void missingNonOptionalRecordComponentIsError() {
        assertEquals(ErrorCode.NO_SUCH_FIELD,
                assertThrows(SimdjsonError.class,
                        () -> JsonConverter.fromJson("{\"x\":1}", Point.class)).error());
    }

    @Test
    void missingOptionalComponentBecomesEmpty() {
        Person p = JsonConverter.fromJson("{\"full_name\":\"Grace\",\"age\":85}", Person.class);
        assertEquals(Optional.empty(), p.nickname());
    }

    @Test
    void extraFieldsAreIgnored() {
        Point p = JsonConverter.fromJson("{\"x\":1,\"y\":2,\"z\":3,\"extra\":\"ignored\"}", Point.class);
        assertEquals(new Point(1, 2), p);
    }

    @Test
    void missingPojoFieldKeepsDefault() {
        Widget w = JsonConverter.fromJson("{\"name\":\"partial\"}", Widget.class);
        assertEquals("partial", w.name);
        assertEquals(0, w.count);
        assertFalse(w.active);
        assertEquals(null, w.pressure);
    }

    // ------------------------------------------------------------------ bytes / UTF-8

    @Test
    void fromJsonBytesUtf8() {
        byte[] json = "{\"full_name\":\"Jos\u00e9 \u00c5\u00e4\u00f6\",\"age\":30}"
                .getBytes(StandardCharsets.UTF_8);
        Person p = JsonConverter.fromJson(json, Person.class);
        assertEquals("Jos\u00e9 \u00c5\u00e4\u00f6", p.name());
        assertEquals(30, p.age());
    }

    @Test
    void fromJsonStringEscapes() {
        Person p = JsonConverter.fromJson(
                "{\"full_name\":\"line\\nbreak \\u00e9\",\"age\":1}", Person.class);
        assertEquals("line\nbreak \u00e9", p.name());
    }

    // ------------------------------------------------------------------ DOM interop

    @Test
    void fromDomConvertsSubtree() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"data\":{\"x\":1,\"y\":2},\"other\":[1,2]}");
            DomElement data = root.atKey("data");
            assertEquals(new Point(1, 2), JsonConverter.fromDom(data, Point.class));
        }
    }

    @Test
    void fromDomWithTypeReference() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"points\":[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}]}");
            List<Point> points = JsonConverter.fromDom(root.atKey("points"),
                    new TypeReference<List<Point>>() {});
            assertEquals(List.of(new Point(1, 2), new Point(3, 4)), points);
        }
    }

    @Test
    void fromDomMatchesFromJson() {
        String json = "{\"make\":\"Toyota\",\"model\":\"Camry\",\"year\":2018,"
                + "\"tirePressure\":[40.1,39.9]}";
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(json);
            assertEquals(JsonConverter.fromJson(json, Car.class),
                    JsonConverter.fromDom(root, Car.class));
        }
    }

    // ------------------------------------------------------------------ on-demand interop

    @Test
    void fromOnDemandDocumentAndValue() {
        try (var parser = new org.simdjson.ondemand.OnDemandParser()) {
            var doc = parser.iterate("{\"x\":1,\"y\":2}");
            assertEquals(new Point(1, 2), JsonConverter.fromOnDemand(doc, Point.class));

            var doc2 = parser.iterate("[{\"x\":1,\"y\":2}]");
            List<Point> points = JsonConverter.fromOnDemand(doc2,
                    new TypeReference<List<Point>>() {});
            assertEquals(List.of(new Point(1, 2)), points);
        }
    }

    @Test
    void fromOnDemandValueOfNestedField() {
        try (var parser = new org.simdjson.ondemand.OnDemandParser()) {
            var doc = parser.iterate("{\"home\":{\"x\":1,\"y\":2}}");
            assertEquals(new Point(1, 2), JsonConverter.fromOnDemand(doc.atKey("home"), Point.class));
        }
    }

    // ------------------------------------------------------------------ errors / robustness

    @Test
    void malformedJsonThrows() {
        assertThrows(SimdjsonError.class, () -> JsonConverter.fromJson("{\"x\":1", Point.class));
        assertThrows(SimdjsonError.class, () -> JsonConverter.fromJson("[1,2", new TypeReference<List<Integer>>() {}));
    }

    @Test
    void typeMismatchThrows() {
        assertEquals(ErrorCode.INCORRECT_TYPE,
                assertThrows(SimdjsonError.class,
                        () -> JsonConverter.fromJson("\"not an object\"", Point.class)).error());
        assertEquals(ErrorCode.INCORRECT_TYPE,
                assertThrows(SimdjsonError.class,
                        () -> JsonConverter.fromJson("{\"x\":\"oops\",\"y\":2}", Point.class)).error());
    }

    @Test
    void nullArgumentsRejected() {
        assertThrows(NullPointerException.class, () -> JsonConverter.fromJson((String) null, Point.class));
        assertThrows(NullPointerException.class, () -> JsonConverter.fromJson("{}", (Class<Point>) null));
        assertThrows(NullPointerException.class,
                () -> JsonConverter.deserializerFor((Class<?>) null));
    }

    @Test
    void unsupportedTypeThrows() {
        assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("[]", new TypeReference<List<?>>() {}));
    }

    // ------------------------------------------------------------------ caching / consistency

    @Test
    void deserializersAreCached() {
        assertSame(JsonConverter.deserializerFor(Point.class),
                JsonConverter.deserializerFor(Point.class));
        assertSame(JsonConverter.deserializerFor(Car.class),
                JsonConverter.deserializerFor(Car.class));
        assertNotSame(JsonConverter.deserializerFor(Point.class),
                JsonConverter.deserializerFor(Car.class));
    }

    @Test
    void repeatedConversionIsStable() {
        String json = "{\"x\":1,\"y\":2}";
        assertEquals(new Point(1, 2), JsonConverter.fromJson(json, Point.class));
        assertEquals(new Point(1, 2), JsonConverter.fromJson(json, Point.class));
        assertEquals(new Point(1, 2), JsonConverter.fromJson(json, Point.class));
    }

    @Test
    void manyDifferentTypesInSequence() {
        assertEquals(1, JsonConverter.fromJson("1", Integer.class));
        assertEquals("s", JsonConverter.fromJson("\"s\"", String.class));
        assertEquals(new Point(1, 2), JsonConverter.fromJson("{\"x\":1,\"y\":2}", Point.class));
        assertEquals(Level.LOW, JsonConverter.fromJson("\"LOW\"", Level.class));
        assertEquals(List.of(1, 2), JsonConverter.fromJson("[1,2]", new TypeReference<List<Integer>>() {}));
    }

    // ------------------------------------------------------------------ TypeReference

    @Test
    void typeReferenceCapturesType() {
        TypeReference<List<Point>> ref = new TypeReference<>() {};
        assertEquals("java.util.List<org.simdjson.convert.JsonConverterTest$Point>",
                ref.getType().getTypeName());
    }

    @Test
    void typeReferenceToString() {
        assertEquals("TypeReference<java.util.List<java.lang.String>>",
                new TypeReference<List<String>>() {}.toString());
    }
}