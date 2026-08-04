package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates on-demand value access for scalar documents in comma_delimited mode, cross-checked
 * against the C++ ondemand::document_stream (C++ get_int64 on "1,2,3,4" returns 1,2,3,4).
 * This exercises the peek_root_length uint32-wrap behavior for the last document in a batch.
 */
class StreamCommaScalarValueTest {

    @Test
    void ondemandCommaScalarValues() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1,2,3,4".getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED);
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L, 4L), got);
        }
    }

    @Test
    void ondemandCommaMixedScalars() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String in = "1,2,{\"a\":{\"b\":3}},4,[1,2],5";
            OnDemandDocumentStream stream = parser.iterateMany(in.getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED);
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(stream.source());
                switch (d.type()) {
                    case NUMBER: d.getInt64(); break;
                    case OBJECT: d.getObject(); break;
                    case ARRAY: d.getArray(); break;
                    default: break;
                }
            }
            assertEquals(List.of("1", "2", "{\"a\":{\"b\":3}}", "4", "[1,2]", "5"), got);
        }
    }
}
