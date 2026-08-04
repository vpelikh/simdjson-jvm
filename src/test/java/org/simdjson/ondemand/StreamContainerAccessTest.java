package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates container (array/object) root value access for documents in a stream, in both
 * backends. Exercises checkRootArray/checkRootObject in streaming mode.
 */
class StreamContainerAccessTest {

    @Test
    void ondemandArrayDocuments() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("[1,2]\n[3,4]\n".getBytes(StandardCharsets.UTF_8));
            List<List<Long>> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                List<Long> elems = new ArrayList<>();
                for (OnDemandValue v : d.getArray()) {
                    elems.add(v.getInt64());
                }
                got.add(elems);
            }
            assertEquals(List.of(List.of(1L, 2L), List.of(3L, 4L)), got);
        }
    }

    @Test
    void ondemandObjectDocuments() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("{\"a\":1}\n{\"a\":2}\n".getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
        }
    }

    @Test
    void domArrayDocuments() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("[1,2]\n[3,4]\n".getBytes(StandardCharsets.UTF_8));
            List<List<Long>> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                List<Long> elems = new ArrayList<>();
                for (org.simdjson.dom.DomElement e : d.getArray()) {
                    elems.add(e.getInt64());
                }
                got.add(elems);
            }
            assertEquals(List.of(List.of(1L, 2L), List.of(3L, 4L)), got);
        }
    }

    @Test
    void domObjectDocuments() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("{\"a\":1}\n{\"a\":2}\n".getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(d.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
        }
    }
}
