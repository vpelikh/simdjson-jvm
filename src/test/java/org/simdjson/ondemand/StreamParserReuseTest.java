package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates parser reuse across document streams and single-document iterates in both backends.
 */
class StreamParserReuseTest {

    @Test
    void ondemandReusesParserAcrossStreamsAndIterate() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // First stream
            List<Long> a = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany("1\n2\n")) a.add(d.getInt64());
            assertEquals(List.of(1L, 2L), a);

            // Single-document iterate reusing the same parser
            assertEquals(5L, parser.iterate("5").getInt64());

            // Second stream with larger batch
            List<Long> b = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany("{\"x\":10}\n{\"x\":20}\n"))
                b.add(d.atKey("x").getInt64());
            assertEquals(List.of(10L, 20L), b);
        }
    }

    @Test
    void ondemandReusesParserWithDifferentFormats() {
        try (OnDemandParser parser = new OnDemandParser()) {
            List<Long> a = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany("1\n2\n")) a.add(d.getInt64());
            List<Long> b = new ArrayList<>();
            // json_sequence format on the same parser
            byte[] rs = {0x1E, '7', '\n', 0x1E, '8', '\n'};
            for (OnDemandDocument d : parser.iterateMany(rs, 64, StreamFormat.JSON_SEQUENCE)) b.add(d.getInt64());
            assertEquals(List.of(1L, 2L), a);
            assertEquals(List.of(7L, 8L), b);
        }
    }

    @Test
    void domReusesParserAcrossStreams() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            List<Long> a = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : parser.parseMany("1\n2\n")) a.add(d.getInt64());
            // A larger document forces the parser's document to grow capacity.
            StringBuilder big = new StringBuilder("[");
            for (int i = 0; i < 2000; i++) big.append(i).append(',');
            big.append("0]");
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : parser.parseMany(big.toString() + "\n3\n"))
                got.add(1L); // just exercise parsing of a large document
            int smallCount = 0;
            for (org.simdjson.dom.DomElement d : parser.parseMany("9\n")) { smallCount++; assertEquals(9L, d.getInt64()); }
            assertEquals(List.of(1L, 2L), a);
            assertEquals(2, got.size());
            assertEquals(1, smallCount);
        }
    }
}
