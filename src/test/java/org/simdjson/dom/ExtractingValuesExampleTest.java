package org.simdjson.dom;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Port of the C++ {@code c++/tests/dom/extracting_values_example.cpp} example.
 *
 * <p>The C++ program parses the padded string {@code "1.2"} and extracts a {@code double} via
 * {@code parser.parse(numberstring).get(value)}. The upstream single-header build prints
 * {@code 1.2}; this test asserts the DOM API returns the same value.
 */
class ExtractingValuesExampleTest {

    @Test
    void extractDoubleFromScalar() {
        try (DomParser parser = new DomParser()) {
            DomElement element = parser.parse("1.2");
            assertEquals(1.2, element.getDouble());
        }
    }
}