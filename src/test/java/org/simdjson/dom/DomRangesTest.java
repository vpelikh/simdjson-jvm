package org.simdjson.dom;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Port of the C++ {@code c++/tests/dom/ranges_test.cpp} suite ({@code ranges_test}).
 *
 * <p>The C++ test iterates a parsed DOM array through a {@code std::ranges} transform view that
 * projects each element to its {@code "model"} field. Java's {@link DomArray} is an
 * {@link Iterable}, so the equivalent is a plain enhanced-for over the array applying the same
 * projection. Expected values match the upstream C++ single-header build:
 * {@code Camry}, {@code Soul}, {@code Tercel}.
 */
class DomRangesTest {

    private static final String CARS = """
            [
              { "make": "Toyota", "model": "Camry",  "year": 2018, "tire_pressure": [ 40.1, 39.9, 37.7, 40.4 ] },
              { "make": "Kia",    "model": "Soul",   "year": 2012, "tire_pressure": [ 30.1, 31.0, 28.6, 28.7 ] },
              { "make": "Toyota", "model": "Tercel", "year": 1999, "tire_pressure": [ 29.8, 30.0, 30.2, 30.5 ] }
            ]
            """;

    @Test
    void transformModel() {
        try (DomParser parser = new DomParser()) {
            DomArray cars = parser.parse(CARS).getArray();
            List<String> models = new ArrayList<>();
            for (DomElement car : cars) {
                models.add(car.atKey("model").getString());
            }
            assertEquals(List.of("Camry", "Soul", "Tercel"), models);
        }
    }

    @Test
    void transformModelRoundTrips() {
        // The projected field must equal the same value reached directly by navigation.
        try (DomParser parser = new DomParser()) {
            DomArray cars = parser.parse(CARS).getArray();
            List<String> projected = new ArrayList<>();
            List<String> direct = new ArrayList<>();
            for (DomElement car : cars) {
                projected.add(car.atKey("model").getString());
            }
            direct.add(cars.at(0).atKey("model").getString());
            direct.add(cars.at(1).atKey("model").getString());
            direct.add(cars.at(2).atKey("model").getString());
            assertEquals(direct, projected);
        }
    }
}