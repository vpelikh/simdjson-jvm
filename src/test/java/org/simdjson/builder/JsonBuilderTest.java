package org.simdjson.builder;

import org.junit.jupiter.api.Test;
import org.simdjson.SimdjsonError;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Exercises {@link JsonBuilder}: begin/end object and array sequences, add_field /
 * add_value, nesting, and string escaping.
 */
class JsonBuilderTest {

    @Test
    void emptyObjectProducesValidJson() {
        assertEquals("{}", new JsonBuilder().beginObject().endObject().toString());
    }

    @Test
    void emptyArrayProducesValidJson() {
        assertEquals("[]", new JsonBuilder().beginArray().endArray().toString());
    }

    @Test
    void objectWithFields() {
        JsonBuilder b = new JsonBuilder();
        String json = b.beginObject()
                .addField("name", "Alice")
                .addField("age", 30L)
                .addField("active", true)
                .endObject()
                .toString();
        assertEquals("{\"name\":\"Alice\",\"age\":30,\"active\":true}", json);
    }

    @Test
    void arrayWithValues() {
        JsonBuilder b = new JsonBuilder();
        String json = b.beginArray()
                .addValue(1L)
                .addValue(2L)
                .addValue(3L)
                .endArray()
                .toString();
        assertEquals("[1,2,3]", json);
    }

    @Test
    void nestedObjectAndArray() {
        JsonBuilder b = new JsonBuilder();
        String json = b.beginObject()
                .addFieldObject("user")
                .addField("id", 7L)
                .endObject()
                .addFieldArray("scores")
                .addValue(1L)
                .addValue(2L)
                .endArray()
                .endObject()
                .toString();
        assertEquals("{\"user\":{\"id\":7},\"scores\":[1,2]}", json);
    }

    @Test
    void stringValuesAreEscaped() {
        JsonBuilder b = new JsonBuilder();
        String json = b.beginObject()
                .addField("msg", "he said \"hi\"")
                .endObject()
                .toString();
        assertEquals("{\"msg\":\"he said \\\"hi\\\"\"}", json);
    }

    @Test
    void nullAndDoubleFields() {
        JsonBuilder b = new JsonBuilder();
        String json = b.beginObject()
                .addFieldNull("empty")
                .addField("pi", 3.14)
                .endObject()
                .toString();
        assertEquals("{\"empty\":null,\"pi\":3.14}", json);
    }

    @Test
    void rawValueFields() {
        JsonBuilder b = new JsonBuilder();
        String json = b.beginObject()
                .addFieldRaw("nested", "{\"x\":1}")
                .endObject()
                .toString();
        assertEquals("{\"nested\":{\"x\":1}}", json);
    }

    @Test
    void addKeyThenValue() {
        JsonBuilder b = new JsonBuilder();
        String json = b.beginObject()
                .addKey("k").addValue(5L)
                .endObject()
                .toString();
        assertEquals("{\"k\":5}", json);
    }

    @Test
    void addStringValueInArray() {
        JsonBuilder b = new JsonBuilder();
        String json = b.beginArray()
                .addStringValue("a")
                .addStringValue("b")
                .endArray()
                .toString();
        assertEquals("[\"a\",\"b\"]", json);
    }

    @Test
    void addFieldArrayAndObjectValue() {
        JsonBuilder b = new JsonBuilder();
        b.beginObject();
        b.addKey("data").addArrayValue().addValue(1L).endArray();
        b.addKey("obj").addObjectValue().addField("z", 9L).endObject();
        b.endObject();
        assertEquals("{\"data\":[1],\"obj\":{\"z\":9}}", b.toString());
    }

    @Test
    void toStringAutoFinishes() {
        JsonBuilder b = new JsonBuilder();
        b.beginObject().addField("a", 1L);
        assertEquals("{\"a\":1}", b.toString());
    }

    @Test
    void finishClosesOpenContainers() {
        JsonBuilder b = new JsonBuilder();
        b.beginArray();
        b.beginObject().addField("x", 2L).endObject();
        b.finish();
        assertEquals("[{\"x\":2}]", b.toString());
    }

    @Test
    void depthTracksOpenContainers() {
        JsonBuilder b = new JsonBuilder();
        assertEquals(0, b.depth());
        b.beginObject();
        assertEquals(1, b.depth());
        b.beginArray();
        assertEquals(2, b.depth());
        b.endArray();
        b.endObject();
        assertEquals(0, b.depth());
    }

    @Test
    void mismatchedEndThrows() {
        JsonBuilder b = new JsonBuilder();
        b.beginObject();
        assertThrows(SimdjsonError.class, b::endArray);
    }

    @Test
    void addingBareValueInObjectThrows() {
        JsonBuilder b = new JsonBuilder();
        b.beginObject();
        assertThrows(SimdjsonError.class, () -> b.addValue(1L));
    }

    @Test
    void secondRootValueThrows() {
        JsonBuilder b = new JsonBuilder();
        b.addValue(1L);
        assertThrows(SimdjsonError.class, () -> b.addValue(2L));
    }

    @Test
    void deeplyNestedBuilder() {
        JsonBuilder b = new JsonBuilder();
        b.beginObject();
        for (int i = 0; i < 50; i++) {
            b.addFieldObject("n" + i);
        }
        b.addField("leaf", 1L);
        for (int i = 0; i < 50; i++) {
            b.endObject();
        }
        b.endObject();
        // Ensure the produced JSON parses (at least structurally).
        assertEquals(0, b.depth());
        assertEquals(true, b.internals().validateStructure());
    }
}