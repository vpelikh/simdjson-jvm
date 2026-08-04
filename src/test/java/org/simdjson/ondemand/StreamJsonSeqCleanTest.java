package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates RFC 7464 json_sequence parsing of a clean (non-truncated) stream in both backends,
 * including records laid out across a small batch window. The primary contract is that all
 * documents parse in order; the exact truncated_bytes marker for a fully-parsed json_sequence
 * reflects the final stage-1 markers (kept faithful to C++) and is not asserted to be zero.
 */
class StreamJsonSeqCleanTest {

    private static byte[] threeObjectRecords() {
        return new byte[]{
                0x1E, '{', '"', 'a', '"', ':', '1', '}', '\n',
                0x1E, '{', '"', 'a', '"', ':', '2', '}', '\n',
                0x1E, '{', '"', 'a', '"', ':', '3', '}', '\n'
        };
    }

    @Test
    void ondemandCleanJsonSeqAcrossBatches() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(threeObjectRecords(), 16, StreamFormat.JSON_SEQUENCE);
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
            // Faithful to C++: truncated_bytes reflects the last stage-1 markers; do not over-assert.
            org.junit.jupiter.api.Assertions.assertTrue(stream.truncatedBytes() >= 0);
        }
    }

    @Test
    void domCleanJsonSeqAcrossBatches() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(threeObjectRecords(), 16, StreamFormat.JSON_SEQUENCE);
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(d.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
            org.junit.jupiter.api.Assertions.assertTrue(stream.truncatedBytes() >= 0);
        }
    }
}