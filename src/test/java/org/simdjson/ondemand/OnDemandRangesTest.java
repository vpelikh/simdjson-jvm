package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Port of the C++ {@code c++/tests/ondemand/ondemand_ranges_tests.cpp} suite
 * ({@code ondemand_ranges_tests}).
 *
 * <p>The C++ test relies on {@code std::ranges} views over the on-demand array/object ranges
 * ({@code ondemand::get_range} / {@code get_key_value_range}). Java exposes the same traversal
 * through {@link OnDemandArray} and {@link OnDemandObject} implementing {@link Iterable}, so the
 * transform views become enhanced-for loops applying the same projection.
 */
class OnDemandRangesTest {

    @Test
    void arrayGetRangeBasic() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[10, 20, 30]");
            List<Long> values = new ArrayList<>();
            for (OnDemandValue elem : doc.getArray()) {
                values.add(elem.getInt64());
            }
            assertEquals(List.of(10L, 20L, 30L), values);
        }
    }

    @Test
    void arrayRangeWithTransform() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[1, 2, 3, 4, 5]");
            List<Long> doubled = new ArrayList<>();
            for (OnDemandValue v : doc.getArray()) {
                doubled.add(v.getInt64() * 2);
            }
            assertEquals(List.of(2L, 4L, 6L, 8L, 10L), doubled);
        }
    }

    @Test
    void arrayRangeStrings() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[\"alpha\", \"beta\", \"gamma\"]");
            List<String> values = new ArrayList<>();
            for (OnDemandValue v : doc.getArray()) {
                values.add(v.getString());
            }
            assertEquals(List.of("alpha", "beta", "gamma"), values);
        }
    }

    @Test
    void arrayRangeEmpty() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[]");
            int count = 0;
            for (OnDemandValue ignored : doc.getArray()) {
                count++;
            }
            assertEquals(0, count);
        }
    }

    @Test
    void arrayRangeNested() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(
                    "[{\"name\": \"Alice\", \"age\": 30}, {\"name\": \"Bob\", \"age\": 25}]");
            List<String> names = new ArrayList<>();
            for (OnDemandValue v : doc.getArray()) {
                names.add(v.atKey("name").getString());
            }
            assertEquals(List.of("Alice", "Bob"), names);
        }
    }

    @Test
    void objectGetRangeBasic() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\": 1, \"b\": 2, \"c\": 3}");
            List<String> keys = new ArrayList<>();
            List<Long> vals = new ArrayList<>();
            for (OnDemandField field : doc.getObject()) {
                keys.add(field.unescapedKey());
                vals.add(field.value().getInt64());
            }
            assertEquals(List.of("a", "b", "c"), keys);
            assertEquals(List.of(1L, 2L, 3L), vals);
        }
    }

    @Test
    void objectGetRangeStrings() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"x\": \"ex\", \"y\": \"why\", \"z\": \"zed\"}");
            List<String> keys = new ArrayList<>();
            List<String> vals = new ArrayList<>();
            for (OnDemandField field : doc.getObject()) {
                keys.add(field.unescapedKey());
                vals.add(field.value().getString());
            }
            assertEquals(List.of("x", "y", "z"), keys);
            assertEquals(List.of("ex", "why", "zed"), vals);
        }
    }

    @Test
    void objectRangeEmpty() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{}");
            int count = 0;
            for (OnDemandField ignored : doc.getObject()) {
                count++;
            }
            assertEquals(0, count);
        }
    }

    @Test
    void getRangeFromResult() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[100, 200, 300]");
            List<Long> values = new ArrayList<>();
            for (OnDemandValue elem : doc.getArray()) {
                values.add(elem.getInt64());
            }
            assertEquals(List.of(100L, 200L, 300L), values);
        }
    }
}