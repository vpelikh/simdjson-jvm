package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates comma_delimited parsing across small batch windows (root-level commas as document
 * boundaries must survive windowing), and the String overload for on-demand.
 */
class StreamCommaBatchTest {

    @Test
    void ondemandCommaDelimitedAcrossBatches() {
        try (OnDemandParser parser = new OnDemandParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 100; i++) {
                sb.append("{\"i\":").append(i).append("},");
            }
            sb.setLength(sb.length() - 1); // drop trailing comma
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany(sb.toString().getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED)) {
                got.add(d.atKey("i").getInt64());
            }
            List<Long> expected = new ArrayList<>();
            for (int i = 0; i < 100; i++) expected.add((long) i);
            assertEquals(expected, got);
        }
    }

    @Test
    void domCommaDelimitedAcrossBatches() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 100; i++) {
                sb.append("{\"i\":").append(i).append("},");
            }
            sb.setLength(sb.length() - 1);
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : parser.parseMany(sb.toString().getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED)) {
                got.add(d.atKey("i").getInt64());
            }
            List<Long> expected = new ArrayList<>();
            for (int i = 0; i < 100; i++) expected.add((long) i);
            assertEquals(expected, got);
        }
    }

    @Test
    void ondemandStringOverload() {
        try (OnDemandParser parser = new OnDemandParser()) {
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany("1\n2\n3\n")) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void domStringOverload() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : parser.parseMany("1\n2\n3\n")) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }
}
