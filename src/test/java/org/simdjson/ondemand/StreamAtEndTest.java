package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates atEnd() (port of document_stream::iterator::at_end) in both backends.
 */
class StreamAtEndTest {

    @Test
    void ondemandAtEndBeforeAndAfterIteration() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1\n2\n3\n".getBytes(StandardCharsets.UTF_8));
            assertFalse(stream.atEnd()); // not consumed yet
            int n = 0;
            for (OnDemandDocument d : stream) { n++; d.getInt64(); }
            assertEquals(3, n);
            assertTrue(stream.atEnd()); // fully consumed
        }
    }

    @Test
    void domAtEndBeforeAndAfterIteration() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("1\n2\n3\n".getBytes(StandardCharsets.UTF_8));
            assertFalse(stream.atEnd());
            int n = 0;
            for (org.simdjson.dom.DomElement d : stream) { n++; }
            assertEquals(3, n);
            assertTrue(stream.atEnd());
        }
    }
}
