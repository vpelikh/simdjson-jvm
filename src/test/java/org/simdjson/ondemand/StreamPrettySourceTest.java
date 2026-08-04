package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates source() for pretty-printed (multi-line, indented) object documents, which exercise
 * the depth-balancing structural walk in the on-demand container source() path.
 */
class StreamPrettySourceTest {

    @Test
    void ondemandPrettyObjectSource() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String doc1 = "{\n  \"a\": 1,\n  \"b\": {\n    \"c\": 2\n  }\n}";
            String doc2 = "{\"a\":3}";
            String json = doc1 + "\n" + doc2 + "\n";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            OnDemandDocumentStream stream = parser.iterateMany(bytes, 128);
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(stream.source());
                d.atKey("a");
            }
            assertEquals(List.of(doc1, doc2), got);
        }
    }

    @Test
    void domPrettyObjectSource() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String doc1 = "{\n  \"a\": 1,\n  \"b\": {\n    \"c\": 2\n  }\n}";
            String doc2 = "{\"a\":3}";
            String json = doc1 + "\n" + doc2 + "\n";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(bytes, 128);
            List<String> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(stream.source());
                d.atKey("a");
            }
            assertEquals(List.of(doc1, doc2), got);
        }
    }
}
