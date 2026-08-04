package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.SimdjsonError;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Validates DOM stream handling of large integers beyond int64, cross-checked against the C++
 * dom::parser::parse_many: 2^63 is a valid uint64 (not bigint), and 2^64 (beyond uint64) yields a
 * BIGINT_ERROR on value access.
 */
class StreamBigIntTest {

    @Test
    void domMaxUint64IsNotBigInt() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            // 2^63 fits in uint64 but not int64 -> classified as uint64, matching C++.
            String big = "9223372036854775808";
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany((big + "\n").getBytes(StandardCharsets.UTF_8));
            List<String> types = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                types.add(d.type().name());
            }
            assertEquals(List.of("UINT64"), types);
        }
    }

    @Test
    void domUint64RawBitPattern() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            // getUint64 returns the raw long bit pattern: 2^63 as signed long = Long.MIN_VALUE.
            String big = "9223372036854775808";
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany((big + "\n").getBytes(StandardCharsets.UTF_8));
            for (org.simdjson.dom.DomElement d : stream) {
                assertEquals(Long.MIN_VALUE, d.getUint64());
            }
        }
    }

    @Test
    void domOversizedIntegerSurfacesError() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            // 2^64 exceeds uint64 -> BIGINT_ERROR on value access (same as C++ dom::parse_many).
            String big = "18446744073709551616";
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany((big + "\n").getBytes(StandardCharsets.UTF_8));
            assertThrows(SimdjsonError.class, () -> {
                for (org.simdjson.dom.DomElement d : stream) {
                    d.getUint64(); // forces the BIGINT_ERROR
                }
            });
        }
    }
}
