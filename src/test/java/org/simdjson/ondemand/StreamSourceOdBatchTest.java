package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Cross-validates ondemand source() for object documents across batch boundaries (30 objects,
 * batch 64) against the C++ ondemand::document_stream source().
 */
class StreamSourceOdBatchTest {

    @Test
    void ondemandObjectSourceAcrossBatches() {
        try (OnDemandParser parser = new OnDemandParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 30; i++) {
                sb.append("{\"i\":").append(i).append("}\n");
            }
            OnDemandDocumentStream stream = parser.iterateMany(sb.toString().getBytes(), 64);
            int n = 0;
            for (OnDemandDocument d : stream) {
                assertEquals("{\"i\":" + n + "}", stream.source(), "doc " + n);
                d.atKey("i").getInt64();
                n++;
            }
            assertEquals(30, n);
        }
    }
}
