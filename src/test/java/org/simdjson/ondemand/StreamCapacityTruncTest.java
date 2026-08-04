package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates truncated_bytes() after a CAPACITY error (document larger than the batch), which
 * per C++ returns len - batch_start.
 */
class StreamCapacityTruncTest {

    private static byte[] bigObject() {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < 10000; i++) b.append(i).append(',');
        b.append("0]");
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void ondemandCapacityTruncatedBytes() {
        try (OnDemandParser parser = new OnDemandParser()) {
            byte[] bytes = bigObject();
            OnDemandDocumentStream stream = parser.iterateMany(bytes, 64);
            SimdjsonError err = org.junit.jupiter.api.Assertions.assertThrows(SimdjsonError.class, () -> {
                for (OnDemandDocument d : stream) { d.getArray(); }
            });
            assertEquals(ErrorCode.CAPACITY, err.error());
            // C++: truncated_bytes() == len - batch_start when error == CAPACITY.
            assertEquals(bytes.length, stream.truncatedBytes());
        }
    }

    @Test
    void domCapacityTruncatedBytes() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            byte[] bytes = bigObject();
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(bytes, 64);
            SimdjsonError err = org.junit.jupiter.api.Assertions.assertThrows(SimdjsonError.class, () -> {
                for (org.simdjson.dom.DomElement d : stream) { }
            });
            assertEquals(ErrorCode.CAPACITY, err.error());
            assertEquals(bytes.length, stream.truncatedBytes());
        }
    }
}
