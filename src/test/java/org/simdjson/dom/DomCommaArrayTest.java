package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates the DOM comma_delimited_array path from a byte[] (which owns a retained padded
 * input) with nested commas and across batch windows, and that the stream is AutoCloseable.
 */
class DomCommaArrayTest {

    @Test
    void commaDelimitedArrayFromByteArrayNestedCommas() {
        try (DomParser parser = new DomParser()) {
            String json = "[{\"a\":1,\"arr\":[1,2,3]},{\"a\":2,\"arr\":[4,5]},{\"a\":3}]";
            List<Long> got = new ArrayList<>();
            for (DomElement d : parser.parseMany(json.getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED_ARRAY)) {
                got.add(d.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void commaDelimitedArrayTryWithResources() {
        // The outer-array strip copies to a fresh PaddedInput; close() must release it.
        try (DomParser parser = new DomParser();
             DomDocumentStream stream = parser.parseMany(
                     "[{\"a\":1},{\"a\":2}]".getBytes(StandardCharsets.UTF_8), 64,
                     StreamFormat.COMMA_DELIMITED_ARRAY)) {
            long sum = 0;
            for (DomElement d : stream) {
                sum += d.atKey("a").getInt64();
            }
            assertEquals(3L, sum);
        }
    }

    @Test
    void commaDelimitedArrayScalarElements() {
        // The outer array can contain scalar elements too.
        try (DomParser parser = new DomParser()) {
            String json = "[1,2,3]";
            List<Long> got = new ArrayList<>();
            for (DomElement d : parser.parseMany(json.getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED_ARRAY)) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }
}
