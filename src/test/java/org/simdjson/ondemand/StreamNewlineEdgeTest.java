package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import org.simdjson.internal.SimdjsonConstants;

import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates newline_delimited edge cases: a final document without a trailing newline, and a
 * large single-line document that spans a batch window.
 */
class StreamNewlineEdgeTest {

    @Test
    void newlineDelimitedLastDocWithoutTrailingNewline() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Third doc has no trailing '\n'.
            String json = "{\"i\":1}\n{\"i\":2}\n{\"i\":3}";
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany(json.getBytes(), 64, StreamFormat.NEWLINE_DELIMITED)) {
                got.add(d.atKey("i").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void newlineDelimitedLargeDocAcrossBatch() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // A large single-line object at the very end of the input with no trailing newline.
            // Use a batch big enough to hold the largest document (as required by simdjson), so
            // only the structural walk / trailing-doc handling is exercised, not a CAPACITY error.
            StringBuilder big = new StringBuilder("{\"i\":1,\"data\":[");
            for (int i = 0; i < 500; i++) big.append(i).append(',');
            big.setLength(big.length() - 1);
            big.append("]}");
            String json = big.toString();
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany(json.getBytes(),
                    big.length() + SimdjsonConstants.SIMDJSON_PADDING, StreamFormat.NEWLINE_DELIMITED)) {
                got.add(d.atKey("i").getInt64());
            }
            assertEquals(List.of(1L), got);
        }
    }
}
