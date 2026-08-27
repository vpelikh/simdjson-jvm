package org.simdjson.benchmark;

import org.junit.jupiter.api.Test;
import org.simdjson.benchmark.harness.JsonCorpus;
import org.simdjson.benchmark.vector.VectorWidth;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the deterministic corpus generators (port of the C++ workload generators) and the Vector
 * API lane-width detector (the benchmark auto-selects the best width).
 */
class CorpusAndVectorTest {

    @Test
    void kostyaCorpusIsValidShape() {
        byte[] bytes = JsonCorpus.kostya(1000);
        String json = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(json.startsWith("{"), "kostya corpus is an object");
        assertTrue(json.contains("\"coordinates\""));
        assertTrue(json.contains("\"opts\""));
        assertTrue(json.contains("\"info\": \"some info\""));
    }

    @Test
    void largeRandomCorpusIsArrayOfPoints() {
        byte[] bytes = JsonCorpus.largeRandom(1000);
        String json = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(json.startsWith("[\n{ \"x\":"), "large_random is an array of x/y/z objects");
    }

    @Test
    void numbersCorpusIsArray() {
        String json = new String(JsonCorpus.numbers(100), StandardCharsets.UTF_8);
        assertTrue(json.startsWith("["));
        assertTrue(json.endsWith("]"));
    }

    @Test
    void streamDatasetProducesRequestedFormat() {
        JsonCorpus.Dataset ndjson =
                JsonCorpus.streamDataset(JsonCorpus.StreamKind.NDJSON, true, 64 * 1024);
        String text = new String(ndjson.bytes(), StandardCharsets.UTF_8);
        assertTrue(text.contains("\"payload\""), "documents carry a payload field");
        assertTrue(ndjson.count() > 0);

        JsonCorpus.Dataset rfc = JsonCorpus.streamDataset(JsonCorpus.StreamKind.JSON_SEQUENCE, true, 64 * 1024);
        assertTrue((rfc.bytes()[0] & 0xFF) == 0x1E, "RFC 7464 sequences start with RS");

        JsonCorpus.Dataset comma =
                JsonCorpus.streamDataset(JsonCorpus.StreamKind.COMMA_DELIMITED, true, 64 * 1024);
        assertTrue((comma.bytes()[0] & 0xFF) == '{', "comma-delimited starts with a document");

        JsonCorpus.Dataset array =
                JsonCorpus.streamDataset(JsonCorpus.StreamKind.COMMA_DELIMITED_ARRAY, true, 64 * 1024);
        assertEquals('[', array.bytes()[0] & 0xFF);
        assertEquals(']', array.bytes()[array.bytes().length - 1] & 0xFF);
    }

    @Test
    void repeatDocumentsExpandsStream() {
        byte[] original = "[\"a\",\"b\"]\n{\"x\":1}\n{\"x\":2}\n".getBytes(StandardCharsets.UTF_8);
        byte[] expanded = JsonCorpus.repeatNdocuments(original, 10_000);
        assertTrue(expanded.length >= 10_000);
        String text = new String(expanded, StandardCharsets.UTF_8);
        // The header line appears once; the data lines repeat.
        assertEquals(1, text.split("\\[\"a\",\"b\"\\]", -1).length - 1);
    }

    @Test
    void vectorWidthIsDetected() {
        int bits = VectorWidth.preferredBits();
        assertTrue(bits >= 128, "expected at least 128-bit preferred vector width, got " + bits);
        assertEquals(bits, VectorWidth.preferredIntBits());
        assertNotNull(VectorWidth.report());
        assertTrue(VectorWidth.report().contains("preferred=" + bits));
    }

    @Test
    void vectorWidthAutoSelectsWhenUnrequested() {
        // Under the Gradle test JVM no VECTOR_BITS property is set, so the JVM picks the width.
        int requested = VectorWidth.requestedBits();
        if (requested < 0) {
            assertTrue(VectorWidth.matchesRequest());
        } else {
            // If the build did set a width, it must be a supported one.
            assertTrue(requested >= 128);
        }
    }
}