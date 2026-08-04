package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates newline_delimited with escaped newlines (\n) and escaped quotes inside string values.
 * skip_to_delimiter scans raw bytes for a line feed; escaped sequences (\\n, \\") are not real
 * line feeds and must not be mistaken for document boundaries.
 */
class StreamNewlineEscapedTest {

    @Test
    void ondemandNewlineEscapedInString() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // JSON strings containing `\n` and `\"` (escaped) must not split the document.
            String json = "{\"a\":\"line1\\nline2\"}\n{\"a\":\"quote\\\" end\"}\n";
            OnDemandDocumentStream stream = parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 128, StreamFormat.NEWLINE_DELIMITED);
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.atKey("a").getString());
            }
            assertEquals(List.of("line1\nline2", "quote\" end"), got);
        }
    }
}
