package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates rawJson() (consume-and-return-raw-text) on on-demand stream documents, which
 * exercises the document consume path in streaming mode.
 */
class StreamRawJsonTest {

    @Test
    void ondemandStreamRawJson() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("{\"a\":1}\n[1,2]\n42\n".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.rawJson());
            }
            // In a document stream, raw_json spans to the next structural and thus includes the
            // trailing separator (newline) -- matching the C++ ondemand document_stream raw_json
            // output: [{"a":1}\n][[1,2]\n][42\n].
            assertEquals(List.of("{\"a\":1}\n", "[1,2]\n", "42\n"), got);
        }
    }

    @Test
    void ondemandStreamGetValueForContainers() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("{\"a\":1}\n[1,2]\n".getBytes(StandardCharsets.UTF_8));
            List<JsonType> types = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                // getValue() works for array/object roots; scalar roots throw SCALAR_DOCUMENT_AS_VALUE.
                types.add(d.getValue().type());
            }
            assertEquals(List.of(JsonType.OBJECT, JsonType.ARRAY), types);
        }
    }
}
