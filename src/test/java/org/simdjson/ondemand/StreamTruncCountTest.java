package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates the exact truncated-byte count equals the trailing partial document's length,
 * and that the on-demand document object is reused (same instance) across iteration, matching
 * C++ (one document instance re-anchored per batch).
 */
class StreamTruncCountTest {

    @Test
    void ondemandTruncatedBytesEqualsPartialDocLength() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String complete = "{\"a\":1}\n{\"a\":2}\n";
            String partial = "{\"a\":3";   // unterminated -> truncated
            byte[] input = (complete + partial).getBytes(StandardCharsets.UTF_8);
            OnDemandDocumentStream stream = parser.iterateMany(input);
            int count = 0;
            for (OnDemandDocument d : stream) { count++; d.atKey("a").getInt64(); }
            assertEquals(2, count);
            assertEquals(partial.length(), stream.truncatedBytes(),
                    "truncatedBytes must equal the partial trailing document length");
        }
    }

    @Test
    void ondemandReusesSameDocumentInstance() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument first = null;
            OnDemandDocument last = null;
            for (OnDemandDocument d : parser.iterateMany("1\n2\n3\n".getBytes(StandardCharsets.UTF_8))) {
                if (first == null) { first = d; }
                last = d;
                d.getInt64();
            }
            // C++ reuses a single document reference across the stream; all yielded instances are
            // the same object (re-anchored).
            org.junit.jupiter.api.Assertions.assertSame(first, last);
        }
    }
}
