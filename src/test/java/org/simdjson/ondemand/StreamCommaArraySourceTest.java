package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates source() for comma_delimited_array object elements (elements of a JSON array treated
 * as documents), in on-demand and DOM streams.
 */
class StreamCommaArraySourceTest {

    @Test
    void ondemandCommaArrayObjectSources() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "[{\"a\":1},{\"a\":2},{\"a\":3}]";
            OnDemandDocumentStream stream = parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED_ARRAY);
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(stream.source());
                d.atKey("a");
            }
            assertEquals(List.of("{\"a\":1}", "{\"a\":2}", "{\"a\":3}"), got);
        }
    }

    @Test
    void domCommaArrayObjectSources() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String json = "[{\"a\":1},{\"a\":2},{\"a\":3}]";
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(
                    json.getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED_ARRAY);
            List<String> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(stream.source());
                d.atKey("a");
            }
            assertEquals(List.of("{\"a\":1}", "{\"a\":2}", "{\"a\":3}"), got);
        }
    }
}
