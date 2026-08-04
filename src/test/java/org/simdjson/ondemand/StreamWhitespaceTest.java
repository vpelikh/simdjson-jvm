package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates whitespace-only and leading-whitespace document streams in both backends.
 */
class StreamWhitespaceTest {

    @Test
    void ondemandWhitespaceOnlyYieldsNoDocuments() {
        try (OnDemandParser parser = new OnDemandParser()) {
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany("   \n\t  ".getBytes(StandardCharsets.UTF_8))) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(), got);
        }
    }

    @Test
    void ondemandLeadingWhitespace() {
        try (OnDemandParser parser = new OnDemandParser()) {
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany("  \n 1\n\t2\n".getBytes(StandardCharsets.UTF_8))) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
        }
    }

    @Test
    void domWhitespaceOnlyYieldsNoDocuments() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : parser.parseMany("   \n\t  ".getBytes(StandardCharsets.UTF_8))) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(), got);
        }
    }

    @Test
    void domLeadingWhitespace() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : parser.parseMany("  \n 1\n\t2\n".getBytes(StandardCharsets.UTF_8))) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
        }
    }
}
