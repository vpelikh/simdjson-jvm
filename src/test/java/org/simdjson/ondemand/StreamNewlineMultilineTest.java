package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates newline_delimited with a fully-consumed multi-line document (real newlines inside the
 * JSON). When the document is fully consumed, depth returns to the doc boundary and the
 * delimiter-jump fast path is not taken, so a multi-line object parses correctly.
 */
class StreamNewlineMultilineTest {

    @Test
    void ondemandNewlineFullyConsumedMultiline() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Two multi-line objects separated by a blank line. Each is FULLY consumed via a full
            // object iteration, so newline_delimited must not jump at the inner newlines.
            String json = "{\n  \"a\": 1\n}\n\n{\n  \"a\": 2\n}\n";
            OnDemandDocumentStream stream = parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 256, StreamFormat.NEWLINE_DELIMITED);
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                // Fully consume the object.
                got.add(d.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
        }
    }
}
