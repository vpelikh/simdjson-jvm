package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates currentIndex() after the newline_delimited skip (an unread object remainder jumped to
 * the next newline), ensuring the next document's start index is still reported correctly.
 */
class StreamSkipIndexTest {

    @Test
    void ondemandSkipRemainderKeepsCurrentIndex() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"id\":1,\"extra\":[1,2,3]}\n{\"id\":2}\n{\"id\":3}\n";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            OnDemandDocumentStream stream = parser.iterateMany(bytes, 128, StreamFormat.NEWLINE_DELIMITED);
            List<Integer> starts = new ArrayList<>();
            List<Long> ids = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                starts.add(stream.currentIndex());
                ids.add(d.atKey("id").getInt64()); // partial read; remainder skipped
            }
            assertEquals(List.of(1L, 2L, 3L), ids);
            // Starts must be monotonic and reflect the true document boundaries.
            assertEquals(3, starts.size());
            assertEquals(0, (int) starts.get(0));
            assertEquals(stringOffset(bytes, "{\"id\":2"), (int) starts.get(1));
            assertEquals(stringOffset(bytes, "{\"id\":3"), (int) starts.get(2));
        }
    }

    private static int stringOffset(byte[] bytes, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.UTF_8);
        outer:
        for (int i = 0; i <= bytes.length - n.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (bytes[i + j] != n[j]) continue outer;
            }
            return i;
        }
        return -1;
    }
}
