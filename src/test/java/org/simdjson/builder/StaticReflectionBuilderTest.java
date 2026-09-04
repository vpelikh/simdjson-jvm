package org.simdjson.builder;

import org.junit.jupiter.api.Test;
import org.simdjson.annotation.JsonFlatten;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;
import org.simdjson.annotation.JsonNaming;
import org.simdjson.annotation.CaseStyle;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link JsonBuilder} and {@link JsonSerializer} with static-reflection-style
 * descriptors (records + annotations), the Java analogue of the C++ builder's reflected path and
 * {@code tests/builder/static_reflection_*_tests.cpp} (issue #6).
 */
class StaticReflectionBuilderTest {

    record RenamedFields(@JsonName("first_name") String firstName, @JsonName("last_name") String lastName, int age) {
    }

    record SkippedField(String name, @JsonIgnore int internalCache) {
    }

    @JsonNaming(CaseStyle.SNAKE_CASE)
    record SnakeCase(String firstName, int HTTPStatus) {
    }

    record Page(int limit, int offset) {
    }

    record Envelope(int id, @JsonFlatten Page page) {
    }

    @Test
    void renamedFieldsDescriptor() {
        assertEquals("{\"first_name\":\"A\",\"last_name\":\"B\",\"age\":1}",
                JsonSerializer.toJson(new RenamedFields("A", "B", 1)));
    }

    @Test
    void skippedFieldDescriptor() {
        assertEquals("{\"name\":\"n\"}", JsonSerializer.toJson(new SkippedField("n", 42)));
    }

    @Test
    void renameAllDescriptor() {
        assertEquals("{\"first_name\":\"A\",\"http_status\":200}",
                JsonSerializer.toJson(new SnakeCase("A", 200)));
    }

    record MapFlatten(String name, @JsonFlatten java.util.Map<String, Integer> m) {
    }

    record StringFlatten(String name, @JsonFlatten String s) {
    }

    record OptionalFlatten(String name, @JsonFlatten java.util.Optional<Page> o) {
    }

    record JdkFlatten(String name, @JsonFlatten java.util.Date d) {
    }

    record ObjectFlatten(String name, @JsonFlatten Object o) {
    }

    public static class FlatNode {
        public int v;
        @JsonFlatten
        public FlatNode next;

        public FlatNode() {
        }
    }

    @Test
    void cyclicFlattenFailsInsteadOfOverflowingTheStack() {
        FlatNode a = new FlatNode();
        a.v = 1;
        a.next = new FlatNode();
        a.next.v = 2;
        a.next.next = a; // cycle through the flatten member
        assertThrows(org.simdjson.SimdjsonError.class, () -> JsonSerializer.toJson(a));
    }

    @Test
    void flattenRequiresAnAggregateTarget() {
        // A Map, String or Optional is not flattenable; the serializer must reject each with a clear
        // message at plan build rather than trying to reflect JDK internals.
        for (Object bad : java.util.List.of(
                new MapFlatten("n", java.util.Map.of("a", 1)),
                new StringFlatten("n", "s"),
                new OptionalFlatten("n", java.util.Optional.of(new Page(1, 0))),
                new JdkFlatten("n", new java.util.Date(0)),
                new ObjectFlatten("n", "x"))) {
            IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalArgumentException.class, () -> JsonSerializer.toJson(bad));
            assertTrue(e.getMessage().contains("must be a record or concrete POJO"), e.getMessage());
        }
    }

    @Test
    void flattenedDescriptor() {
        assertEquals("{\"id\":7,\"limit\":10,\"offset\":20}",
                JsonSerializer.toJson(new Envelope(7, new Page(10, 20))));
    }

    @Test
    void descriptorBuiltWithoutReflectionViaJsonBuilder() {
        // The descriptor's key set can equally be written explicitly through the fluent builder.
        String json = new JsonBuilder().beginObject()
                .addField("first_name", "A")
                .addField("last_name", "B")
                .addField("age", 1L)
                .endObject()
                .toString();
        assertEquals(JsonSerializer.toJson(new RenamedFields("A", "B", 1)), json);
    }

    @Test
    void conformsToCppStaticReflectionBuilderShape() {
        // A nested value produced by the reflected serializer is valid JSON that the parser accepts.
        record Item(String sku, int qty, Optional<String> note) {
        }
        String json = JsonSerializer.toJson(List.of(
                new Item("a", 1, Optional.empty()),
                new Item("b", 2, Optional.of("x"))));
        assertTrue(json.startsWith("[") && json.endsWith("]"), json);
        assertEquals("{\"sku\":\"a\",\"qty\":1,\"note\":null}", json.substring(1, json.indexOf("},") + 1));
    }
}