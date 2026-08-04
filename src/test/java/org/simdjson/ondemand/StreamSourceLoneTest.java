package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates source() for a lone object/array document (the last document in a batch), which
 * exercises the next_structural_index - 1 indexing in the DOM object source path.
 */
class StreamSourceLoneTest {

    @Test
    void ondemandLoneObject() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("{\"a\":1}".getBytes());
            for (OnDemandDocument d : stream) {
                assertEquals("{\"a\":1}", stream.source());
                d.atKey("a").getInt64();
            }
        }
    }

    @Test
    void ondemandLoneArray() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("[1,2,3]".getBytes());
            for (OnDemandDocument d : stream) {
                assertEquals("[1,2,3]", stream.source());
                d.getArray();
            }
        }
    }

    @Test
    void domLoneObject() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("{\"a\":1}".getBytes());
            for (org.simdjson.dom.DomElement d : stream) {
                assertEquals("{\"a\":1}", stream.source());
                d.atKey("a").getInt64();
            }
        }
    }

    @Test
    void domLoneArray() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("[1,2,3]".getBytes());
            for (org.simdjson.dom.DomElement d : stream) {
                assertEquals("[1,2,3]", stream.source());
                d.getArray();
            }
        }
    }
}
