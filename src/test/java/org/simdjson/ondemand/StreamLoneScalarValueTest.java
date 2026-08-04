package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates value access for a lone scalar document stream (single scalar, no trailing newline)
 * in both backends, exercising the last-document scalar extent path.
 */
class StreamLoneScalarValueTest {

    @Test
    void ondemandLoneScalar() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("42".getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(42L), got);
        }
    }

    @Test
    void ondemandLoneStringScalar() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("\"hi\"".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.getString());
            }
            assertEquals(List.of("hi"), got);
        }
    }

    @Test
    void domLoneScalar() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("42".getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(42L), got);
        }
    }
}
