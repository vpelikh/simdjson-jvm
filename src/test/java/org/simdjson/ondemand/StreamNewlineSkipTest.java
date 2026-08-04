package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates the newline_delimited one-doc-per-line convention, where an unread remainder of a
 * document can be skipped by jumping to the next newline rather than walking its structure.
 */
class StreamNewlineSkipTest {

    @Test
    void newlineDelimitedSkipsUnreadRemainderOfObject() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Two multi-field objects, one per line. Only the "id" field is read; the unread
            // remainder must be skipped by jumping to the next newline.
            String json = "{\"id\":1,\"extraA\":[1,2,3],\"extraB\":{\"x\":1}}\n"
                    + "{\"id\":2,\"extraC\":[4,5,6]}\n"
                    + "{\"id\":3}\n";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            OnDemandDocumentStream stream = parser.iterateMany(bytes, 128, StreamFormat.NEWLINE_DELIMITED);
            List<Long> got = new ArrayList<>();
            List<Integer> starts = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                starts.add(stream.currentIndex());
                got.add(d.atKey("id").getInt64()); // partial consumption; remainder skipped
            }
            assertEquals(List.of(1L, 2L, 3L), got);
            assertEquals(3, starts.size());
            assertTrue(starts.get(1) > starts.get(0));
            assertTrue(starts.get(2) > starts.get(1));
        }
    }

    @Test
    void newlineDelimitedMatchesWhitespaceForSingleLineObjects() {
        // Same input parsed as whitespace-delimited must produce the same ids.
        String json = "{\"id\":1}\n{\"id\":2}\n{\"id\":3}\n";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        List<Long> nl = new ArrayList<>();
        try (OnDemandParser p = new OnDemandParser()) {
            for (OnDemandDocument d : p.iterateMany(bytes, 128, StreamFormat.NEWLINE_DELIMITED)) {
                nl.add(d.atKey("id").getInt64());
            }
        }
        List<Long> ws = new ArrayList<>();
        try (OnDemandParser p = new OnDemandParser()) {
            for (OnDemandDocument d : p.iterateMany(bytes, 128, StreamFormat.WHITESPACE_DELIMITED)) {
                ws.add(d.atKey("id").getInt64());
            }
        }
        assertEquals(nl, ws);
        assertEquals(List.of(1L, 2L, 3L), nl);
    }
}