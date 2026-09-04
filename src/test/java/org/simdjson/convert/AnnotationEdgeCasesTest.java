package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.simdjson.builder.JsonSerializer;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Java analogue of {@code tests/builder/static_reflection_edge_cases_tests.cpp} (issue #6):
 * empty values and strings that need escaping, round-tripped through the reflected serializer and
 * the typed deserializer.
 */
class AnnotationEdgeCasesTest {

    record EmptyValues(String empty_string, List<Integer> empty_vector, Optional<Integer> null_optional) {
    }

    @Test
    void emptyValues() {
        EmptyValues e = new EmptyValues("", List.of(), Optional.empty());
        String json = JsonSerializer.toJson(e);
        assertTrue(json.contains("\"empty_string\":\"\""), json);
        assertTrue(json.contains("\"empty_vector\":[]"), json);
        assertTrue(json.contains("\"null_optional\":null"), json);
        assertEquals(e, JsonConverter.fromJson(json, EmptyValues.class));
    }

    record SpecialChars(String quotes, String backslashes, String newlines, String unicode,
            char null_char) {
    }

    @Test
    void specialCharactersAreEscaped() {
        SpecialChars test = new SpecialChars(
                "He said \"Hello\"", "Path\\to\\file", "Line1\nLine2\tTabbed", "Caf\u00e9 r\u00e9sum\u00e9",
                '\0');
        String json = JsonSerializer.toJson(test);
        assertTrue(json.contains("\\\"Hello\\\""), json);
        assertTrue(json.contains("\\\\to\\\\"), json);
        assertTrue(json.contains("\\n"), json);
        assertTrue(json.contains("\\t"), json);
        assertTrue(json.contains("\\u0000"), json);
    }

    record SpecialCharsNoNull(String quotes, String backslashes, String newlines, String unicode) {
    }

    @Test
    void specialCharactersRoundTrip() {
        SpecialCharsNoNull test = new SpecialCharsNoNull(
                "He said \"Hello\"", "Path\\to\\file", "Line1\nLine2\tTabbed", "Caf\u00e9 r\u00e9sum\u00e9");
        assertEquals(test, JsonConverter.fromJson(JsonSerializer.toJson(test), SpecialCharsNoNull.class));
    }

    // ---------------------------------------------------------------- compile-time structure

    record Key3(String nestedKey) {
    }

    record BasicCompileTime(String key1, long key2, Key3 key3, List<Integer> key4) {
    }

    @Test
    void basicCompileTimeStructure() {
        // Mirrors tests/compile_time/basic_compile_time_tests.cpp: the parsed literal exposes typed,
        // navigable members with a nested object and an array.
        String literal = "{\"key1\": \"value1\", \"key2\": 42, "
                + "\"key3\": {\"nestedKey\": \"nestedValue\"}, \"key4\": [1, 2, 3]}";
        BasicCompileTime parsed = CompileTimeJson.parse(literal, BasicCompileTime.class);
        assertEquals("value1", parsed.key1());
        assertEquals(42, parsed.key2());
        assertEquals("nestedValue", parsed.key3().nestedKey());
        assertEquals(List.of(1, 2, 3), parsed.key4());
    }

    record NoValidationUser(String name, long age, String email) {
    }

    static final String NO_VALIDATION_JSON =
            "{\"name\":\"Alice\",\"age\":30,\"email\":\"alice@example.com\"}";

    @Test
    void pathAndPointerAccessMatchTheCppNoValidationTests() {
        // Mirrors tests/ondemand/compile_time_no_validation_tests.cpp: simple field, integer field
        // and their JSON pointer equivalents.
        assertEquals("Alice",
                CompileTimeJson.extractFrom(NO_VALIDATION_JSON, "$.name", String.class));
        assertEquals(30L,
                CompileTimeJson.extractFrom(NO_VALIDATION_JSON, "$.age", Long.class));
        try (org.simdjson.ondemand.OnDemandParser parser = new org.simdjson.ondemand.OnDemandParser()) {
            var doc = parser.iterate(NO_VALIDATION_JSON).getValue();
            assertEquals("Alice",
                    CompileTimeJson.extractPointer(doc, "/name", String.class));
        }
        try (org.simdjson.ondemand.OnDemandParser parser = new org.simdjson.ondemand.OnDemandParser()) {
            var doc = parser.iterate(NO_VALIDATION_JSON).getValue();
            assertEquals(30L,
                    CompileTimeJson.extractPointer(doc, "/age", Long.class));
        }
    }
}