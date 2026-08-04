package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates whitespace-delimited streams with space separation (not just newlines) and no
 * trailing delimiter, exercising the last-batch boundary computation, in both backends.
 */
class StreamSpaceSeparatedTest {

    @Test
    void ondemandSpaceSeparatedScalars() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1 2 3".getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) { got.add(d.getInt64()); }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void ondemandMixedWhitespace() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1\t2 3\n4".getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) { got.add(d.getInt64()); }
            assertEquals(List.of(1L, 2L, 3L, 4L), got);
        }
    }

    @Test
    void domSpaceSeparatedScalars() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("1 2 3".getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) { got.add(d.getInt64()); }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }
}
