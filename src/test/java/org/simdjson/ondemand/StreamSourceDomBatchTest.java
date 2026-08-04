package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Cross-validates DOM source() for object documents across batch boundaries (30 objects, batch 64)
 * against the C++ dom::document_stream source() ([{"i":0}] ... [{"i":29}]).
 */
class StreamSourceDomBatchTest {

    @Test
    void domObjectSourceAcrossBatches() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 30; i++) {
                sb.append("{\"i\":").append(i).append("}\n");
            }
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(sb.toString().getBytes(), 64);
            List<String> got = new ArrayList<>();
            int n = 0;
            for (org.simdjson.dom.DomElement d : stream) {
                assertEquals("{\"i\":" + n + "}", stream.source(), "doc " + n);
                n++;
            }
            assertEquals(30, n);
        }
    }
}
