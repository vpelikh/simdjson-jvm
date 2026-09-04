package org.simdjson.builder;

import org.junit.jupiter.api.Test;
import org.simdjson.convert.JsonConverter;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.FracturedJson;
import org.simdjson.dom.FracturedJsonOptions;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Java analogue of {@code tests/builder/static_reflection_enum_tests.cpp} and
 * {@code static_reflection_fractured_json_tests.cpp} (issue #6): enum (de)serialization through the
 * reflected path, and reflected values fed to the fractured-JSON formatter producing valid JSON.
 */
class ReflectionEnumAndFracturedTest {

    enum Color {
        Red, Green, Blue
    }

    record EnumStruct(Color color, int value) {
    }

    @Test
    void enumSerialization() {
        assertTrue(JsonSerializer.toJson(new EnumStruct(Color.Red, 42)).contains("\"color\":\"Red\""));
        assertTrue(JsonSerializer.toJson(new EnumStruct(Color.Green, 1)).contains("\"color\":\"Green\""));
        assertTrue(JsonSerializer.toJson(new EnumStruct(Color.Blue, 1)).contains("\"color\":\"Blue\""));
    }

    enum Status {
        Active, Inactive, Pending
    }

    record StatusStruct(Status status, String name) {
    }

    @Test
    void enumDeserialization() {
        assertEquals(new StatusStruct(Status.Active, "test1"),
                JsonConverter.fromJson("{\"status\":\"Active\",\"name\":\"test1\"}", StatusStruct.class));
        assertEquals(new StatusStruct(Status.Inactive, "test2"),
                JsonConverter.fromJson("{\"status\":\"Inactive\",\"name\":\"test2\"}", StatusStruct.class));
        assertEquals(new StatusStruct(Status.Pending, "test3"),
                JsonConverter.fromJson("{\"status\":\"Pending\",\"name\":\"test3\"}", StatusStruct.class));
    }

    enum Priority {
        Low, Medium, High, Critical
    }

    record Task(Priority priority, String description, int id) {
    }

    @Test
    void enumRoundTrip() {
        Task original = new Task(Priority.High, "Important task", 123);
        String json = JsonSerializer.toJson(original);
        assertTrue(json.contains("\"priority\":\"High\""), json);
        assertTrue(json.contains("\"description\":\"Important task\""), json);
        assertTrue(json.contains("\"id\":123"), json);
        assertEquals(original, JsonConverter.fromJson(json, Task.class));
    }

    // ---------------------------------------------------------------- fractured JSON

    record SimpleUser(long id, String name, boolean active) {
    }

    @Test
    void reflectedValueToFracturedJsonIsValid() {
        String output = FracturedJson.fracturedJsonString(
                JsonSerializer.toJson(new SimpleUser(42, "Charlie", false)));
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse(output);
            assertEquals(42, doc.atKey("id").getInt64());
            assertEquals("Charlie", doc.atKey("name").getString());
            assertEquals(false, doc.atKey("active").getBool());
        }
    }

    record Row(long id, String name, boolean active) {
    }

    record TableTestData(List<Row> users) {
    }

    @Test
    void fracturedJsonTableFormatIsValid() {
        TableTestData data = new TableTestData(List.of(
                new Row(1, "Alice", true), new Row(2, "Bob", false),
                new Row(3, "Carol", true), new Row(4, "Dave", false)));
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setEnableTableFormat(true);
        String formatted = FracturedJson.fracturedJsonString(JsonSerializer.toJson(data), opts);
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse(formatted);
            assertEquals(4, doc.atKey("users").getArray().size());
        }
    }

    @Test
    void fracturedJsonRoundTrip() {
        SimpleUser original = new SimpleUser(123, "TestUser", true);
        String formatted = FracturedJson.fracturedJsonString(JsonSerializer.toJson(original));
        assertEquals(original, JsonConverter.fromJson(formatted, SimpleUser.class));
    }
}