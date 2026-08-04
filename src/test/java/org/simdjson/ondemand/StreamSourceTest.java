package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates {@code source()} (the raw text of the current document) against known inputs, matching
 * the C++ document_stream::iterator::source semantics in both backends.
 */
class StreamSourceTest {

    @Test
    void ondemandObjectSources() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("{\"a\":1}\n{\"a\":2}\n".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(stream.source());
                d.atKey("a").getInt64();
            }
            assertEquals(List.of("{\"a\":1}", "{\"a\":2}"), got);
        }
    }

    @Test
    void ondemandScalarSources() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1\n2\ntrue\n".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(stream.source());
                if (d.type() == org.simdjson.ondemand.JsonType.BOOLEAN) { d.getBool(); } else { d.getInt64(); }
            }
            assertEquals(List.of("1", "2", "true"), got);
        }
    }

    @Test
    void domObjectSources() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("{\"a\":1}\n{\"a\":2}\n".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(stream.source());
                d.atKey("a").getInt64();
            }
            assertEquals(List.of("{\"a\":1}", "{\"a\":2}"), got);
        }
    }

    @Test
    void domScalarSources() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany("1\n2\ntrue\n".getBytes(StandardCharsets.UTF_8));
            List<String> got = new ArrayList<>();
            List<org.simdjson.dom.ElementType> types = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(stream.source());
                types.add(d.type());
            }
            assertEquals(List.of("1", "2", "true"), got);
            assertEquals(List.of(org.simdjson.dom.ElementType.INT64,
                            org.simdjson.dom.ElementType.INT64,
                            org.simdjson.dom.ElementType.BOOL),
                    types);
        }
    }

    @Test
    void domCommaDelimitedSources() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(
                    "{\"a\":1},{\"a\":2},{\"a\":3}".getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED);
            List<String> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(stream.source());
                d.atKey("a").getInt64();
            }
            assertEquals(List.of("{\"a\":1}", "{\"a\":2}", "{\"a\":3}"), got);
        }
    }
}
