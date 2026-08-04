package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates deeply-nested container documents in a stream, accessing the innermost value via a
 * JSON pointer, in both backends.
 */
class StreamDeepNestTest {

    private static String nested(int depth) {
        StringBuilder inner = new StringBuilder("\"v\"");
        for (int i = 0; i < depth; i++) {
            inner = new StringBuilder("{\"a\":").append(inner).append("}");
        }
        return inner.toString();
    }

    private static String pointer(int depth) {
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < depth; i++) path.append("/a");
        return path.toString();
    }

    @Test
    void ondemandDeepNestedObjects() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = nested(8);
            OnDemandDocumentStream stream = parser.iterateMany(json.getBytes(StandardCharsets.UTF_8), 64);
            List<String> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.atPointer(pointer(8)).getString());
            }
            assertEquals(List.of("v"), got);
        }
    }

    @Test
    void domDeepNestedObjects() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String json = nested(8);
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(json.getBytes(StandardCharsets.UTF_8), 64);
            List<String> got = new ArrayList<>();
            for (org.simdjson.dom.DomElement d : stream) {
                got.add(d.atPointer(pointer(8)).getString());
            }
            assertEquals(List.of("v"), got);
        }
    }
}
