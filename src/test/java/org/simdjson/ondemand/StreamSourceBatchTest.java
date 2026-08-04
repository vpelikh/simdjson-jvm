package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates source() for scalar documents across batch boundaries. (The C++ reference crashes on
 * this case due to a batch-relative/absolute index mix in its experimental scalar source(); the
 * Java port uses absolute offsets and must return the correct scalar text for every document.)
 */
class StreamSourceBatchTest {

    @Test
    void ondemandScalarSourceAcrossBatches() {
        try (OnDemandParser parser = new OnDemandParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 50; i++) {
                sb.append(i).append('\n');
            }
            OnDemandDocumentStream stream = parser.iterateMany(sb.toString().getBytes(), 64);
            int n = 0;
            for (OnDemandDocument d : stream) {
                assertEquals(Integer.toString(n), stream.source(), "doc " + n);
                d.getInt64();
                n++;
            }
            assertEquals(50, n);
        }
    }

    @Test
    void domScalarSourceAcrossBatches() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 50; i++) {
                sb.append(i).append('\n');
            }
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(sb.toString().getBytes(), 64);
            int n = 0;
            for (org.simdjson.dom.DomElement d : stream) {
                assertEquals(Integer.toString(n), stream.source(), "doc " + n);
                n++;
            }
            assertEquals(50, n);
        }
    }
}
