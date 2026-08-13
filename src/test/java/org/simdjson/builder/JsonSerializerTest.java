package org.simdjson.builder;

import org.junit.jupiter.api.Test;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Exercises {@link JsonSerializer}: reflection-based serialization of records,
 * POJOs, scalars, enums, nested objects, collections, arrays and maps into JSON.
 */
class JsonSerializerTest {

    // --- helper types ----------------------------------------------------

    private record Point(int x, int y) {
    }

    @SuppressWarnings("unused")
    private record User(
            @JsonName("full_name") String name,
            int age,
            Point point,
            @JsonIgnore String secret) {
    }

    private enum Color {
        RED, GREEN, BLUE
    }

    @SuppressWarnings("unused")
    private record Tagged(String label, Color color) {
    }

    @SuppressWarnings("unused")
    private static class Bean {
        public String a = "x";
        @JsonName("the_b")
        public int b = 5;
        public transient String skipMe = "nope";
        @JsonIgnore
        public String ignored = "ignored";
        private double d = 1.5;

        public double getD() {
            return d;
        }
    }

    @SuppressWarnings("unused")
    private record Wrap(List<Integer> nums, Map<String, String> m, String[] arr, int[] ints) {
    }

    // --- scalars ----------------------------------------------------------

    @Test
    void writesPrimitives() {
        assertEquals("3", JsonSerializer.toJson(3));
        assertEquals("3", JsonSerializer.toJson(3L));
        assertEquals("3.14", JsonSerializer.toJson(3.14));
        assertEquals("true", JsonSerializer.toJson(true));
        assertEquals("null", JsonSerializer.toJson(null));
    }

    @Test
    void writesStringAndChar() {
        assertEquals("\"hello\"", JsonSerializer.toJson("hello"));
        assertEquals("\"a\"", JsonSerializer.toJson('a'));
        assertEquals("\"hi\\\"x\"", JsonSerializer.toJson("hi\"x"));
    }

    @Test
    void writesEnum() {
        assertEquals("\"RED\"", JsonSerializer.toJson(Color.RED));
    }

    @Test
    void writesOptional() {
        assertEquals("5", JsonSerializer.toJson(Optional.of(5)));
        assertEquals("null", JsonSerializer.toJson(Optional.empty()));
        assertEquals("null", JsonSerializer.toJson(Optional.ofNullable(null)));
    }

    // --- records ----------------------------------------------------------

    @Test
    void writesRecord() {
        assertEquals("{\"x\":3,\"y\":7}", JsonSerializer.toJson(new Point(3, 7)));
    }

    @Test
    void writesNestedRecord() {
        assertEquals("{\"full_name\":\"a\",\"age\":2,\"point\":{\"x\":1,\"y\":2}}",
                JsonSerializer.toJson(new User("a", 2, new Point(1, 2), "s3cret")));
    }

    @Test
    void writesRecordWithEnumField() {
        assertEquals("{\"label\":\"hi\",\"color\":\"GREEN\"}",
                JsonSerializer.toJson(new Tagged("hi", Color.GREEN)));
    }

    // --- POJO -------------------------------------------------------------

    @Test
    void writesPojo() {
        assertEquals("{\"a\":\"x\",\"the_b\":5,\"d\":1.5}",
                JsonSerializer.toJson(new Bean()));
    }

    // --- containers -------------------------------------------------------

    @Test
    void writesCollection() {
        assertEquals("[1,2,3]", JsonSerializer.toJson(java.util.List.of(1, 2, 3)));
        assertEquals("[]", JsonSerializer.toJson(java.util.List.of()));
    }

    @Test
    void writesSet() {
        // order for a Set is unspecified; use a deterministic LinkedHashSet
        assertEquals("[\"x\",\"y\"]",
                JsonSerializer.toJson(new java.util.LinkedHashSet<>(List.of("x", "y"))));
    }

    @Test
    void writesArray() {
        assertEquals("[1,2,3]", JsonSerializer.toJson(new int[]{1, 2, 3}));
        assertEquals("[\"a\",\"b\"]", JsonSerializer.toJson(new String[]{"a", "b"}));
        assertEquals("[]", JsonSerializer.toJson(new int[0]));
    }

    @Test
    void writesMap() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("a", 1);
        m.put("b", 2);
        assertEquals("{\"a\":1,\"b\":2}", JsonSerializer.toJson(m));
    }

    @Test
    void writesNestedContainers() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", List.of(1, 2));
        m.put("obj", new Point(3, 4));
        assertEquals("{\"list\":[1,2],\"obj\":{\"x\":3,\"y\":4}}", JsonSerializer.toJson(m));
    }

    // --- write into builder ----------------------------------------------

    @Test
    void writesIntoExistingBuilder() {
        JsonStringBuilder sb = new JsonStringBuilder();
        JsonSerializer.toJson(sb, new Point(1, 2));
        assertEquals("{\"x\":1,\"y\":2}", sb.toString());
    }

    @Test
    void writesWrap() {
        Wrap w = new Wrap(List.of(1, 2), Map.of("k", "v"), new String[]{"a"}, new int[]{9});
        assertEquals("{\"nums\":[1,2],\"m\":{\"k\":\"v\"},\"arr\":[\"a\"],\"ints\":[9]}",
                JsonSerializer.toJson(w));
    }

    // --- round-trip: serializer omits @JsonIgnore, deserializer uses default -------

    @Test
    void recordComponentJsonIgnoreRoundTrip() throws Exception {
        // User with an @JsonIgnore component: ser excludes "secret", deser restores the default.
        User u = new User("a", 2, new Point(1, 2), "s3cret");
        String json = JsonSerializer.toJson(u);
        assertEquals("{\"full_name\":\"a\",\"age\":2,\"point\":{\"x\":1,\"y\":2}}", json);

        try (org.simdjson.ondemand.OnDemandParser parser =
                     new org.simdjson.ondemand.OnDemandParser()) {
            org.simdjson.ondemand.OnDemandDocument doc = parser.iterate(json);
            User round = doc.deserialize(
                    org.simdjson.ondemand.StdDeserializer.forClass(User.class));
            // Ignored component receives the default (null for a reference type).
            assertEquals("a", round.name());
            assertEquals(2, round.age());
            assertEquals(new Point(1, 2), round.point());
            assertEquals(null, round.secret());
        }
    }
}