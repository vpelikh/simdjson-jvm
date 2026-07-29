package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.annotation.JsonName;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the generic on-demand deserializer (issue #10 completion): {@link Deserializer},
 * {@link StdDeserializer} and {@link KeySelector}. The scenarios mirror the C++ on-demand
 * deserialization tests ({@code ondemand_car_deserialization.cpp} and
 * {@code ondemand_car_tag_invoke_deserialization.cpp}).
 */
class StdDeserializerTest {

    // Mirrors the C++ `Car` struct.
    record Car(String make, String model, int year, List<Double> tirePressure) {
    }

    record Point(int x, int y) {
    }

    record Person(@JsonName("full_name") String name, int age, Optional<String> nickname) {
    }

    enum Color {
        RED, GREEN, BLUE
    }

    // A POJO with a no-arg constructor and mutable fields.
    public static class Widget {
        public String name;
        public int count;
        public boolean active;
        @JsonName("tire_pressure")
        public List<Double> pressure;

        public Widget() {
        }
    }

    // ------------------------------------------------------------------ built-ins

    @Test
    void builtInScalars() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(42, parser.iterate("42")
                    .deserialize(StdDeserializer.forInteger()));
            assertEquals(42L, parser.iterate("42")
                    .deserialize(StdDeserializer.forLong()));
            assertEquals(3.5, parser.iterate("3.5")
                    .deserialize(StdDeserializer.forDouble()), 1e-12);
            assertEquals(3.5f, parser.iterate("3.5")
                    .deserialize(StdDeserializer.forFloat()), 1e-6);
            assertEquals(true, parser.iterate("true")
                    .deserialize(StdDeserializer.forBoolean()));
            assertEquals("hi", parser.iterate("\"hi\"")
                    .deserialize(StdDeserializer.forString()));
            assertEquals('x', parser.iterate("\"x\"")
                    .deserialize(StdDeserializer.forChar()));
        }
    }

    @Test
    void charRejectsNonSingleChar() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("\"ab\"")
                            .deserialize(StdDeserializer.forChar())).error());
        }
    }

    // ------------------------------------------------------------------ collections

    @Test
    void listOfInts() {
        try (OnDemandParser parser = new OnDemandParser()) {
            List<Integer> got = parser.iterate("[1,2,3]")
                    .deserialize(StdDeserializer.forList(StdDeserializer.forInteger()));
            assertEquals(List.of(1, 2, 3), got);
        }
    }

    @Test
    void listOfRecords() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}]";
            List<Point> got = parser.iterate(json)
                    .deserialize(StdDeserializer.forListOf(Point.class));
            assertEquals(List.of(new Point(1, 2), new Point(3, 4)), got);
        }
    }

    @Test
    void collectionFailurePropagates() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Second element is a string where an int is expected.
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("[1,\"x\"]")
                            .deserialize(StdDeserializer.forList(StdDeserializer.forInteger()))).error());
        }
    }

    @Test
    void setOfStrings() {
        try (OnDemandParser parser = new OnDemandParser()) {
            Set<String> got = parser.iterate("[\"a\",\"b\",\"a\"]")
                    .deserialize(StdDeserializer.forSet(StdDeserializer.forString()));
            assertEquals(Set.of("a", "b"), got);
        }
    }

    // ------------------------------------------------------------------ maps

    @Test
    void mapOfStrings() {
        try (OnDemandParser parser = new OnDemandParser()) {
            Map<String, String> got = parser.iterate("{\"make\":\"Toyota\",\"model\":\"Camry\"}")
                    .deserialize(StdDeserializer.forMap(StdDeserializer.forString()));
            assertEquals(Map.of("make", "Toyota", "model", "Camry"), got);
        }
    }

    @Test
    void mapOfRecords() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"p1\":{\"x\":1,\"y\":2},\"p2\":{\"x\":3,\"y\":4}}";
            Map<String, Point> got = parser.iterate(json)
                    .deserialize(StdDeserializer.forMapOf(Point.class));
            assertEquals(new Point(1, 2), got.get("p1"));
            assertEquals(new Point(3, 4), got.get("p2"));
        }
    }

    // ------------------------------------------------------------------ optionals

    @Test
    void optionalPresentAndAbsent() {
        try (OnDemandParser parser = new OnDemandParser()) {
            Optional<Integer> present = parser.iterate("42")
                    .deserialize(StdDeserializer.forOptional(StdDeserializer.forInteger()));
            assertEquals(Optional.of(42), present);

            Optional<Integer> nul = parser.iterate("null")
                    .deserialize(StdDeserializer.forOptional(StdDeserializer.forInteger()));
            assertEquals(Optional.empty(), nul);
        }
    }

    // ------------------------------------------------------------------ records / POJOs

    @Test
    void recordDeserialization() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"make\":\"Toyota\",\"model\":\"Camry\",\"year\":2018,"
                    + "\"tirePressure\":[40.1,39.9]}";
            Car car = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Car.class));
            assertEquals(new Car("Toyota", "Camry", 2018, List.of(40.1, 39.9)), car);
        }
    }

    @Test
    void recordFromObjectValue() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"p\":{\"x\":5,\"y\":6}}";
            OnDemandDocument doc = parser.iterate(json);
            Point p = doc.atKey("p").deserialize(StdDeserializer.forClass(Point.class));
            assertEquals(new Point(5, 6), p);
        }
    }

    @Test
    void recordWithJsonNameAnnotation() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // "full_name" maps to the `name` component via @JsonName.
            String json = "{\"full_name\":\"Alice\",\"age\":30,\"nickname\":\"Al\"}";
            Person p = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Person.class));
            assertEquals(new Person("Alice", 30, Optional.of("Al")), p);
        }
    }

    @Test
    void recordOptionalMemberMayBeAbsent() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"full_name\":\"Bob\",\"age\":25}";
            Person p = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Person.class));
            assertEquals(new Person("Bob", 25, Optional.empty()), p);
        }
    }

    @Test
    void recordMissingRequiredIsNoSuchField() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"make\":\"Toyota\",\"model\":\"Camry\"}";
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> parser.iterate(json)
                            .deserialize(StdDeserializer.forClass(Car.class))).error());
        }
    }

    @Test
    void pojoDeserialization() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"name\":\"gear\",\"count\":7,\"active\":true,"
                    + "\"tire_pressure\":[1.0,2.0]}";
            Widget w = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Widget.class));
            assertEquals("gear", w.name);
            assertEquals(7, w.count);
            assertTrue(w.active);
            assertEquals(List.of(1.0, 2.0), w.pressure);
        }
    }

    // A record holding a POJO field; exercises forType dispatching POJOs from a component.
    record WidgetHolder(Widget widget, int id) {
    }

    @Test
    void pojoNestedInsideRecord() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"widget\":{\"name\":\"g\",\"count\":2,\"active\":true,"
                    + "\"tire_pressure\":[1.0]},\"id\":9}";
            WidgetHolder holder = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(WidgetHolder.class));
            assertEquals("g", holder.widget().name);
            assertEquals(2, holder.widget().count);
            assertEquals(9, holder.id());
        }
    }

    // ------------------------------------------------------------------ enums

    @Test
    void enumDeserialization() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(Color.RED, parser.iterate("\"RED\"")
                    .deserialize(StdDeserializer.forEnum(Color.class)));
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("\"MAUVE\"")
                            .deserialize(StdDeserializer.forEnum(Color.class))).error());
        }
    }

    // ------------------------------------------------------------------ custom deserializer

    @Test
    void customLambdaDeserializer() {
        Deserializer<Point> point = val -> {
            OnDemandObject obj = val.getObject();
            return new Point(obj.atKey("x").getInt32(), obj.atKey("y").getInt32());
        };
        try (OnDemandParser parser = new OnDemandParser()) {
            Point p = parser.iterate("{\"x\":9,\"y\":10}").deserialize(point);
            assertEquals(new Point(9, 10), p);
        }
    }

    // ------------------------------------------------------------------ value-level (non-root) deserialization

    /** A multi-level record exercising recursive deserialization of enum + optional-list + map. */
    record Deep(LevelS level, Optional<List<PointS>> points, LabelsS labels) {
    }

    record PointS(int x, int y) {
    }

    record LabelsS(Map<String, Integer> map) {
    }

    enum LevelS {
        LOW, HIGH
    }

    @Test
    void deserializesValueLevelArrayNotAtDocumentRoot() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"arr\":[1,2,3]}");
            List<Integer> got = doc.atKey("arr")
                    .deserialize(StdDeserializer.forList(StdDeserializer.forInteger()));
            assertEquals(List.of(1, 2, 3), got);
        }
    }

    @Test
    void deserializesEnumFromNestedValue() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"lvl\":\"HIGH\"}");
            assertEquals(LevelS.HIGH, doc.atKey("lvl")
                    .deserialize(StdDeserializer.forEnum(LevelS.class)));
        }
    }

    @Test
    void deserializesDeeplyNestedRecord() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"level\":\"HIGH\",\"points\":[{\"x\":1,\"y\":2}],"
                    + "\"labels\":{\"map\":{\"a\":5}}}";
            Deep d = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Deep.class));
            assertEquals(LevelS.HIGH, d.level());
            assertEquals(Optional.of(List.of(new PointS(1, 2))), d.points());
            assertEquals(Map.of("a", 5), d.labels().map());
        }
    }

    @Test
    void intBoundaryValues() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(Integer.MAX_VALUE, parser.iterate("2147483647")
                    .deserialize(StdDeserializer.forInteger()));
            assertEquals(Integer.MIN_VALUE, parser.iterate("-2147483648")
                    .deserialize(StdDeserializer.forInteger()));
            assertEquals(Long.MIN_VALUE, parser.iterate("-9223372036854775808")
                    .deserialize(StdDeserializer.forLong()));
        }
    }

    // ------------------------------------------------------------------ forEach / KeySelector

    @Test
    void objectForEachWithKeySelector() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"x\":3,\"ignored\":99,\"y\":4}");
            KeySelector sel = KeySelector.of("x", "y");
            final int[] xs = new int[2];
            ErrorCode e = doc.getObject().forEach(sel, (index, value) -> {
                if (index == 0) {
                    xs[0] = value.getInt32();
                } else if (index == 1) {
                    xs[1] = value.getInt32();
                }
                return ErrorCode.SUCCESS;
            });
            assertEquals(ErrorCode.SUCCESS, e);
            assertEquals(3, xs[0]);
            assertEquals(4, xs[1]);
        }
    }
}