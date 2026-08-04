package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates source() for a lone scalar document (single scalar, no trailing delimiter) in both
 * backends, exercising the last-document scalar source() extent path.
 */
class StreamLoneScalarSourceTest {

    @Test
    void ondemandLoneScalarSource() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("42".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(stream.source());
                d.getInt64();
            }
            assertEquals(List.of("42"), got);
        }
    }

    @Test
    void domLoneScalarSource() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("42".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(stream.source());
            }
            assertEquals(List.of("42"), got);
        }
    }
}
