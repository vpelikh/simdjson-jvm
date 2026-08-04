package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Documents the forward-only single-pass nature of document streams: re-iterating the same
 * stream after a full pass yields no further documents (the underlying state is consumed).
 */
class StreamReiterTest {

    @Test
    void ondemandReiterationYieldsNothing() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1\n2\n".getBytes(StandardCharsets.UTF_8));
            int pass1 = 0;
            for (OnDemandDocument d : stream) { pass1++; d.getInt64(); }
            int pass2 = 0;
            for (OnDemandDocument d : stream) { pass2++; }
            assertEquals(2, pass1);
            // Forward-only: a second full pass does not replay the documents.
            assertEquals(0, pass2);
        }
    }

    @Test
    void domReiterationYieldsNothing() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("1\n2\n".getBytes(StandardCharsets.UTF_8));
            int pass1 = 0;
            for (org.simdjson.dom.DomElement d : stream) { pass1++; }
            int pass2 = 0;
            for (org.simdjson.dom.DomElement d : stream) { pass2++; }
            assertEquals(2, pass1);
            assertEquals(0, pass2);
        }
    }
}
