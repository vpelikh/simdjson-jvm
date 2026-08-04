package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates {@link OnDemandDocumentStream#currentIndex()} and the DOM equivalent.
 */
class StreamCurrentIndexTest {

    @Test
    void ondemandCurrentIndexMatchesDocumentStarts() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"a\":1}\n{\"a\":2}\n{\"a\":3}\n";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            OnDemandDocumentStream stream = parser.iterateMany(bytes);
            // Expected start offsets: doc1 at 0, doc2 at 8, doc3 at 16 (each "{\"a\":N}\n" is 8 bytes).
            int[] expected = {0, 8, 16};
            int idx = 0;
            int count = 0;
            for (OnDemandDocument d : stream) {
                assertEquals(expected[idx++], stream.currentIndex(), "doc " + count);
                d.atKey("a").getInt64();
                count++;
            }
            assertEquals(3, count);
        }
    }

    @Test
    void ondemandCurrentIndexMonotonicAcrossBatches() {
        // Across batch windows, currentIndex() must be monotonic and bounded by the input length.
        try (OnDemandParser parser = new OnDemandParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 50; i++) {
                sb.append("{\"i\":").append(i).append("}\n");
            }
            byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
            OnDemandDocumentStream stream = parser.iterateMany(bytes, 64);
            int count = 0;
            int prev = -1;
            for (OnDemandDocument d : stream) {
                int at = stream.currentIndex();
                if (count == 0) {
                    assertEquals(0, at);
                } else {
                    // Never goes backward (pointers advance only forward).
                    assertTrue(at >= prev, "currentIndex regressed: " + at + " < " + prev);
                }
                assertTrue(at >= 0 && at <= bytes.length, "currentIndex out of range: " + at);
                prev = at;
                d.atKey("i").getInt64();
                count++;
            }
            assertEquals(50, count);
        }
    }

    @Test
    void domCurrentIndexMatchesDocumentStarts() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String json = "{\"a\":1}\n{\"a\":2}\n{\"a\":3}\n";
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(json.getBytes(StandardCharsets.UTF_8));
            int[] expected = {0, 8, 16};
            int idx = 0;
            int count = 0;
            for (org.simdjson.dom.DomElement d : stream) {
                assertEquals(expected[idx++], stream.currentIndex(), "doc " + count);
                d.atKey("a").getInt64();
                count++;
            }
            assertEquals(3, count);
        }
    }
}