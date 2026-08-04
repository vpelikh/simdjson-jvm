package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates currentIndex() with leading whitespace (first document starts at a nonzero offset)
 * in both backends.
 */
class StreamLeadWsIndexTest {

    @Test
    void ondemandCurrentIndexWithLeadingWhitespace() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // "1" at offset 4 (space,space,LF,space), "2" at offset 7.
            String json = "  \n 1\n 2\n";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            OnDemandDocumentStream stream = parser.iterateMany(bytes, 64);
            List<Integer> idx = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                idx.add(stream.currentIndex());
                d.getInt64();
            }
            assertEquals(List.of(4, 7), idx);
        }
    }

    @Test
    void domCurrentIndexWithLeadingWhitespace() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String json = "  \n 1\n 2\n";
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(json.getBytes(StandardCharsets.UTF_8), 64);
            List<Integer> idx = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                idx.add(stream.currentIndex());
            }
            assertEquals(List.of(4, 7), idx);
        }
    }
}
