package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.simdjson.builder.JsonSerializer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Java analogue of {@code tests/builder/static_reflection_comprehensive_tests.cpp} (issue #6):
 * a record mixing primitives, strings, optionals and containers (set / list / map) round-trips
 * through the reflected serializer and deserializer. The C++ smart-pointer members have no Java
 * equivalent and are covered by {@code Concepts.isSmartPointer} instead.
 */
class ComprehensiveTypesTest {

    record PrimitiveTypes(boolean bool_val, char char_val, int int_val, double double_val) {
    }

    @Test
    void primitives() {
        PrimitiveTypes test = new PrimitiveTypes(true, 'X', 42, 3.14159);
        String json = JsonSerializer.toJson(test);
        assertTrue(json.contains("\"bool_val\":true"), json);
        assertTrue(json.contains("\"char_val\":\"X\""), json);
        assertTrue(json.contains("\"int_val\":42"), json);
        assertTrue(json.contains("\"double_val\":3.14159"), json);
        assertEquals(test, JsonConverter.fromJson(json, PrimitiveTypes.class));
    }

    record OptionalTypes(Optional<Integer> opt_int_with_value, Optional<String> opt_string_with_value,
            Optional<Integer> opt_int_null, Optional<String> opt_string_null) {
    }

    @Test
    void optionals() {
        OptionalTypes test = new OptionalTypes(Optional.of(42), Optional.of("optional_test"),
                Optional.empty(), Optional.empty());
        String json = JsonSerializer.toJson(test);
        assertTrue(json.contains("\"opt_int_with_value\":42"), json);
        assertTrue(json.contains("\"opt_string_with_value\":\"optional_test\""), json);
        assertTrue(json.contains("\"opt_int_null\":null"), json);
        assertTrue(json.contains("\"opt_string_null\":null"), json);
        assertEquals(test, JsonConverter.fromJson(json, OptionalTypes.class));
    }

    record ContainerTypes(List<Integer> int_vector, Set<String> string_set, Map<String, Integer> string_map) {
    }

    record ContainerSubtypes(ArrayList<Integer> list, HashSet<String> set,
            LinkedHashMap<String, Integer> map) {
    }

    @Test
    void containerSubtypesUseConcreteImplementation() {
        // The concepts.h dispatch instantiates the declared concrete container subtype, rather than
        // failing (List/Set subtypes) or silently producing an empty wrong-typed map.
        ContainerSubtypes c = JsonConverter.fromJson(
                "{\"list\":[1,2],\"set\":[\"x\",\"y\"],\"map\":{\"k\":3}}",
                ContainerSubtypes.class);
        assertEquals(ArrayList.class, c.list().getClass());
        assertEquals(List.of(1, 2), c.list());
        assertEquals(HashSet.class, c.set().getClass());
        assertEquals(java.util.Set.of("x", "y"), c.set());
        assertEquals(LinkedHashMap.class, c.map().getClass());
        assertEquals(Map.of("k", 3), c.map());
    }

    /** A newtype read from a JSON string via its (String) constructor (a plain class, not a record). */
    public static final class Email {
        final String address;

        public Email(String address) {
            this.address = address;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Email e && e.address.equals(address);
        }

        @Override
        public int hashCode() {
            return address.hashCode();
        }

        @Override
        public String toString() {
            return "Email(" + address + ")";
        }
    }

    record HasEmail(Email email, String name) {
    }

    @Test
    void stringConstructibleNewtypeIsReadFromAString() {
        // constructible_from_string_view: a class with a (String) constructor reads a JSON string.
        HasEmail h = JsonConverter.fromJson("{\"email\":\"a@b\",\"name\":\"n\"}", HasEmail.class);
        assertEquals(new Email("a@b"), h.email());
    }

    record EntryHolder(java.util.Map.Entry<String, Integer> entry) {
    }

    @Test
    void mapEntryValueSerializesAsKeyValueObject() {
        // is_pair: a Map.Entry value becomes {"key":..,"value":..} instead of reflecting JDK internals.
        assertEquals("{\"entry\":{\"key\":\"k\",\"value\":1}}",
                JsonSerializer.toJson(new EntryHolder(java.util.Map.entry("k", 1))));
    }

    record Defaults(@org.simdjson.annotation.JsonIgnore java.util.List<String> ignored,
            @org.simdjson.annotation.JsonDefaultValue java.util.List<String> opts, int id) {
    }

    @Test
    void defaultContainersAreNotSharedAcrossInstances() {
        Defaults a = JsonConverter.fromJson("{\"id\":1}", Defaults.class);
        Defaults b = JsonConverter.fromJson("{\"id\":2}", Defaults.class);
        assertNotSame(a.ignored(), b.ignored());
        assertNotSame(a.opts(), b.opts());
        a.opts().add("mutated");
        assertEquals(java.util.List.of(), JsonConverter.fromJson("{\"id\":3}", Defaults.class).opts());
    }

    @Test
    void containers() {
        ContainerTypes test = new ContainerTypes(List.of(1, 2, 3, 4, 5),
                Set.of("apple", "banana", "cherry"), Map.of("key1", 10, "key2", 20, "key3", 30));
        String json = JsonSerializer.toJson(test);
        assertTrue(json.contains("\"int_vector\":[1,2,3,4,5]"), json);
        assertTrue(json.contains("\"string_set\":["), json);
        assertTrue(json.contains("\"string_map\":{"), json);
        ContainerTypes back = JsonConverter.fromJson(json, ContainerTypes.class);
        assertEquals(List.of(1, 2, 3, 4, 5), back.int_vector());
        assertEquals(Set.of("apple", "banana", "cherry"), back.string_set());
        assertEquals(Map.of("key1", 10, "key2", 20, "key3", 30), back.string_map());
    }
}
