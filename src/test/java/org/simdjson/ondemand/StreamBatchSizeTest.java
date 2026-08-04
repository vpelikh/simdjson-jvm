package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates that explicit batch sizes below MINIMAL_BATCH_SIZE (32) are clamped up
 * (C++ `if(batch_size < MINIMAL_BATCH_SIZE) batch_size = MINIMAL_BATCH_SIZE;`), rather
 * than defaulted to DEFAULT_BATCH_SIZE.
 */
class StreamBatchSizeTest {

    @Test
    void ondemandClampsTinyBatchSizeUp() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"i\":1}\n{\"i\":2}\n{\"i\":3}\n";
            // batch_size = 0 must clamp to 32, and still parse all three docs.
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 0, StreamFormat.WHITESPACE_DELIMITED)) {
                got.add(d.atKey("i").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void domClampsTinyBatchSizeUp() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String json = "{\"i\":1}\n{\"i\":2}\n{\"i\":3}\n";
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : parser.parseMany(
                    json.getBytes(StandardCharsets.UTF_8), 0, org.simdjson.StreamFormat.WHITESPACE_DELIMITED)) {
                got.add(d.atKey("i").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }
}
