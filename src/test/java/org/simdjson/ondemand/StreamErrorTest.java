package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates that a malformed document in the middle of a stream surfaces an error (throws or
 * error() sets a nonzero code) rather than silently dropping or continuing, in both backends.
 */
class StreamErrorTest {

    @Test
    void ondemandMalformedMidStream() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Valid, then malformed (unterminated/malformed object), then valid.
            String json = "{\"ok\":1}\n{\"bad\":}\n{\"ok\":2}\n";
            OnDemandDocumentStream stream = parser.iterateMany(json.getBytes(StandardCharsets.UTF_8));
            boolean errored = false;
            int parsed = 0;
            try {
                for (OnDemandDocument d : stream) {
                    d.atKey("ok");
                    parsed++;
                }
            } catch (RuntimeException e) {
                errored = true;
            }
            // Either an error surfaced, or error() reports one; but never a silent success of all docs.
            assertTrue(errored || stream.error() != org.simdjson.ErrorCode.SUCCESS,
                    "malformed document did not surface an error");
        }
    }

    @Test
    void domMalformedMidStream() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String json = "{\"ok\":1}\n{\"bad\":}\n{\"ok\":2}\n";
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(json.getBytes(StandardCharsets.UTF_8));
            boolean errored = false;
            try {
                for (org.simdjson.dom.DomElement d : stream) {
                    d.atKey("ok");
                }
            } catch (RuntimeException e) {
                errored = true;
            }
            assertTrue(errored || stream.error() != org.simdjson.ErrorCode.SUCCESS,
                    "malformed document did not surface an error");
        }
    }
}
