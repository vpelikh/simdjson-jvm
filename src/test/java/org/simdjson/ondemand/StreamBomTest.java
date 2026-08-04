package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates UTF-8 BOM handling at the start of a document stream (C++ strips a leading
 * EF BB BF in iterate_many/parse_many).
 */
class StreamBomTest {

    @Test
    void ondemandStripsLeadingBom() {
        try (OnDemandParser parser = new OnDemandParser()) {
            byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
            byte[] body = "1\n2\n3\n".getBytes(StandardCharsets.UTF_8);
            byte[] input = new byte[bom.length + body.length];
            System.arraycopy(bom, 0, input, 0, bom.length);
            System.arraycopy(body, 0, input, bom.length, body.length);
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany(input)) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void domStripsLeadingBom() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
            byte[] body = "1\n2\n3\n".getBytes(StandardCharsets.UTF_8);
            byte[] input = new byte[bom.length + body.length];
            System.arraycopy(bom, 0, input, 0, bom.length);
            System.arraycopy(body, 0, input, bom.length, body.length);
            List<Long> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : parser.parseMany(input)) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }
}
