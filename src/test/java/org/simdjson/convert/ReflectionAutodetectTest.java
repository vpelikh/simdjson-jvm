package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;
import org.simdjson.builder.JsonSerializer;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Java analogue of {@code tests/reflection_autodetect_tests.cpp} (issue #6): the reflected APIs
 * are detected and work end-to-end for a record mixing a rename, a skip, a nested aggregate and a
 * collection, without any registration or codegen.
 */
class ReflectionAutodetectTest {

    record Address(String city, long zip) {
    }

    record Person(String name, long age, @JsonName("e_mail") String email,
            @JsonIgnore long internal, Address address, List<Long> scores) {
    }

    @Test
    void reflectionApiWorksWithoutRegistration() {
        String json = "{\"name\":\"Ada\",\"age\":36,\"e_mail\":\"ada@example.com\","
                + "\"address\":{\"city\":\"London\",\"zip\":12345},\"scores\":[1,2,3]}";
        Person person = JsonConverter.fromJson(json, Person.class);
        assertEquals("Ada", person.name());
        assertEquals(36, person.age());
        assertEquals("ada@example.com", person.email());
        assertEquals(new Address("London", 12345), person.address());
        assertEquals(List.of(1L, 2L, 3L), person.scores());
        // The skipped member is neither read nor written.
        assertEquals(0, person.internal());

        String out = JsonSerializer.toJson(person);
        assertTrue(out.contains("\"e_mail\""), out);
        assertFalse(out.contains("internal"), out);
    }
}