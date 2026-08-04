package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates trailing-truncation reporting in both document streams.
 */
class StreamTruncationTest {

    @Test
    void ondemandReportsTruncatedTrailingDocument() {
        // Two complete docs followed by a truncated one; STREAMING_FINAL tolerates the trailing
        // garbage and reports how many bytes were not parsed.
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"a\":1}\n{\"a\":2}\n{\"a\":3"; // unterminated last doc
            OnDemandDocumentStream stream = parser.iterateMany(json.getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
            assertTrue(stream.truncatedBytes() > 0, "truncatedBytes()=" + stream.truncatedBytes());
        }
    }

    @Test
    void domReportsTruncatedTrailingDocument() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String json = "{\"a\":1}\n{\"a\":2}\n{\"a\":3"; // unterminated last doc
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(json.getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(d.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
            assertTrue(stream.truncatedBytes() > 0, "truncatedBytes()=" + stream.truncatedBytes());
        }
    }

    @Test
    void ondemandLargeBatchNoTruncationOnFullSubmit() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1\n2\n".getBytes(StandardCharsets.UTF_8));
            int count = 0;
            for (OnDemandDocument d : stream) { count++; d.getInt64(); }
            assertEquals(2, count);
            assertEquals(0, stream.truncatedBytes());
        }
    }

    @Test
    void domLargeBatchNoTruncationOnFullSubmit() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("1\n2\n".getBytes(StandardCharsets.UTF_8));
            int count = 0;
            for (org.simdjson.dom.DomElement d : stream) { count++; d.getInt64(); }
            assertEquals(2, count);
            assertEquals(0, stream.truncatedBytes());
        }
    }

    @Test
    void ondemandJsonSequenceAcrossBatches() {
        // RFC 7464 RS-delimited objects across a small batch window.
        try (OnDemandParser parser = new OnDemandParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 100; i++) {
                sb.append('\u001E').append("{\"i\":").append(i).append("}\n");
            }
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany(
                    sb.toString().getBytes(StandardCharsets.UTF_8), 64, StreamFormat.JSON_SEQUENCE)) {
                got.add(d.atKey("i").getInt64());
            }
            List<Long> expected = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                expected.add((long) i);
            }
            assertEquals(expected, got);
        }
    }
}
