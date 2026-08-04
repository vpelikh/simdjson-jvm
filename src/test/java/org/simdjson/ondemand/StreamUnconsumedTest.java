package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates iterating a document stream without consuming any values (just counting documents).
 * In C++ the iterator advances regardless of whether the user reads each document.
 */
class StreamUnconsumedTest {

    @Test
    void ondemandCountWithoutConsuming() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1\n2\n3\n".getBytes(StandardCharsets.UTF_8));
            int count = 0;
            for (OnDemandDocument d : stream) {
                count++; // do not read the value
            }
            assertEquals(3, count);
        }
    }

    @Test
    void domCountWithoutConsuming() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("1\n2\n3\n".getBytes(StandardCharsets.UTF_8));
            int count = 0;
            for (org.simdjson.dom.DomElement d : stream) {
                count++; // do not read the value
            }
            assertEquals(3, count);
        }
    }

    @Test
    void ondemandCountObjectsWithoutConsuming() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("{\"a\":1}\n{\"a\":2}\n".getBytes(StandardCharsets.UTF_8));
            int count = 0;
            for (OnDemandDocument d : stream) {
                count++;
            }
            assertEquals(2, count);
        }
    }
}
