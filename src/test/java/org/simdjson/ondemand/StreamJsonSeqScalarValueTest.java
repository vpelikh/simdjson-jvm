package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates on-demand scalar VALUE access for RFC 7464 json_sequence documents (not just source),
 * which also exercises peek_root_length. Cross-checked against the C++ stream.
 */
class StreamJsonSeqScalarValueTest {

    @Test
    void ondemandJsonSeqScalarValues() {
        try (OnDemandParser parser = new OnDemandParser()) {
            byte[] in = new byte[]{
                    0x1E, '1', '\n', 0x1E, '2', '\n', 0x1E, '3', '\n'
            };
            OnDemandDocumentStream stream = parser.iterateMany(in, 64, StreamFormat.JSON_SEQUENCE);
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }
}
