package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates that a multi-byte UTF-8 character split across a batch boundary is handled correctly
 * (the batch is trimmed to a complete UTF-8 sequence via trim_partial_utf8), in both backends.
 */
class StreamUtf8BatchTest {

    @Test
    void ondemandUtf8AcrossBatches() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Multi-byte UTF-8 (emojis, accented chars) forcing a batch boundary mid-character.
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 20; i++) {
                sb.append("\"héllo\uD83D\uDE00\u00E9\"").append('\n'); // é, 😀, é
            }
            OnDemandDocumentStream stream = parser.iterateMany(sb.toString().getBytes(StandardCharsets.UTF_8), 32);
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.getString());
            }
            assertEquals(20, got.size());
            for (String s : got) {
                assertEquals("héllo\uD83D\uDE00\u00E9", s);
            }
        }
    }

    @Test
    void domUtf8AcrossBatches() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 20; i++) {
                sb.append("\"héllo\uD83D\uDE00\u00E9\"").append('\n');
            }
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(sb.toString().getBytes(StandardCharsets.UTF_8), 32);
            List<String> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(d.getString());
            }
            assertEquals(20, got.size());
            for (String s : got) {
                assertEquals("héllo\uD83D\uDE00\u00E9", s);
            }
        }
    }
}
