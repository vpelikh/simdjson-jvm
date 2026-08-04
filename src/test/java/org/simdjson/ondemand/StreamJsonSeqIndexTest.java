package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Cross-checks currentIndex() in JSON_SEQUENCE mode across both backends. In this mode
 * structural_indexes[0] points at the actual JSON value past the RS (0x1E) delimiter, so the
 * reported index must skip the RS byte.
 */
class StreamJsonSeqIndexTest {

    private static byte[] rsJson() {
        // Each scalar followed by a newline so the number parser recognizes its end and
        // currentIndex still skips the RS. RS at 0,3,6; values at 1,4,7.
        byte[] b = new byte[]{
                0x1E, '1', '\n', 0x1E, '2', '\n', 0x1E, '3', '\n'
        };
        return b;
    }

    @Test
    void ondemandJsonSeqCurrentIndexSkipsRs() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(rsJson(), 64, StreamFormat.JSON_SEQUENCE);
            int[] expected = {1, 4, 7}; // values at 1,4,7 (past each RS)
            int i = 0;
            int count = 0;
            for (OnDemandDocument d : stream) {
                assertEquals(expected[i++], stream.currentIndex(), "doc " + count);
                assertEquals((long) (count + 1), d.getInt64());
                count++;
            }
            assertEquals(3, count);
        }
    }

    @Test
    void domJsonSeqCurrentIndexSkipsRs() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(rsJson(), 64, StreamFormat.JSON_SEQUENCE);
            int[] expected = {1, 4, 7};
            int i = 0;
            int count = 0;
            for (org.simdjson.dom.DomElement d : stream) {
                assertEquals(expected[i++], stream.currentIndex(), "doc " + count);
                assertEquals((long) (count + 1), d.getInt64());
                count++;
            }
            assertEquals(3, count);
        }
    }
}
