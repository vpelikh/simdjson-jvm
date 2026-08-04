package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates source() for RFC 7464 json_sequence, matching C++ (RS stripped from the source text).
 */
class StreamSourceSeqTest {

    @Test
    void ondemandJsonSeqSources() {
        try (OnDemandParser parser = new OnDemandParser()) {
            byte[] in = new byte[]{
                    0x1E, '1', '\n', 0x1E, '"', 'x', '"', '\n', 0x1E, 't', 'r', 'u', 'e', '\n'
            };
            OnDemandDocumentStream stream = parser.iterateMany(in, 100, StreamFormat.JSON_SEQUENCE);
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(stream.source());
                if (d.type() == JsonType.BOOLEAN) { d.getBool(); } else if (d.type() == JsonType.STRING) { d.getString(); } else { d.getInt64(); }
            }
            assertEquals(List.of("1", "\"x\"", "true"), got);
        }
    }
}
