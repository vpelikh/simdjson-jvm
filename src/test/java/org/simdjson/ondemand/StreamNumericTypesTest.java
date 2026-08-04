package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates various numeric types (int, negative, unsigned, double) as scalar documents in a
 * stream, in both backends. getUint64 returns the raw long bit pattern (0xFFFF... = -1).
 */
class StreamNumericTypesTest {

    @Test
    void ondemandNumericTypes() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String input = "42\n-7\n3.14\n18446744073709551615\n";
            OnDemandDocumentStream stream = parser.iterateMany(input.getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                if (d.getNumber().isDouble()) got.add("d:" + d.getDouble());
                else if (d.getNumber().getNumberType() == NumberType.UNSIGNED_INTEGER) {
                    // raw bit pattern (uint64 as long bits) = -1 for max uint64
                    got.add("u:" + d.getUint64());
                } else got.add("i:" + d.getInt64());
            }
            assertEquals(List.of("i:42", "i:-7", "d:3.14", "u:-1"), got);
        }
    }

    @Test
    void domNumericTypes() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("42\n-7\n3.14\n".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                switch (d.type()) {
                    case INT64: got.add("i:" + d.getInt64()); break;
                    case DOUBLE: got.add("d:" + d.getDouble()); break;
                    default: got.add(d.type().toString());
                }
            }
            assertEquals(List.of("i:42", "i:-7", "d:3.14"), got);
        }
    }
}