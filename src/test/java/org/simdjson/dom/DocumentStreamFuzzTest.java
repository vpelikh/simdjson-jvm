package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import org.simdjson.PaddedInput;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Port of {@code c++/tests/dom/document_stream_fuzz_tests.cpp} and its harness header
 * {@code c++/tests/document_stream_fuzz_test_common.h}.
 *
 * <p>A deterministic pseudo-random corpus of JSON documents is generated, wrapped in
 * {@code {"id":i,"value":...}} envelopes, and laid out in all four stream formats
 * (whitespace-delimited, RFC 7464 JSON sequence, comma-delimited, comma-delimited array). Each
 * stream is then parsed twice through {@link DomParser#parseMany} with a small batch size (so
 * documents straddle batch windows) and every document must match the expected envelope,
 * compared after canonical minification exactly as the C++ test does.
 *
 * <p>The C++ harness seeds a {@code std::mt19937_64}; Java cannot reproduce that generator
 * bit-for-bit, so this port uses a seeded {@link Random} and keeps the <em>structure</em> of the
 * generated corpus (document shapes, formats, batch stress). The invariant under test, not the
 * exact bytes, is what the C++ test verifies.
 */
class DocumentStreamFuzzTest {

    private static final long FIXED_SEED = 0x5eed1234L;
    private static final long BATCH_SIZE = 512;
    private static final int MINIMUM_TOTAL_BYTES = 4096;
    private static final int MINIMUM_DOCUMENT_COUNT = 128;
    private static final String ALPHABET =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 _-/.";

    // ------------------------------------------------------------- generator

    private static char randomChar(Random rng) {
        return ALPHABET.charAt(rng.nextInt(ALPHABET.length()));
    }

    private static String asciiText(Random rng, int minLength, int maxLength) {
        int length = minLength + rng.nextInt(maxLength - minLength + 1);
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(randomChar(rng));
        }
        return sb.toString();
    }

    private static String quote(String text) {
        StringBuilder sb = new StringBuilder(text.length() + 2);
        sb.append('"');
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\\' || ch == '"') {
                sb.append('\\');
            }
            sb.append(ch);
        }
        sb.append('"');
        return sb.toString();
    }

    private static String integerLiteral(Random rng) {
        return Integer.toString(rng.nextInt(2_000_001) - 1_000_000);
    }

    private static String floatLiteral(Random rng) {
        int whole = rng.nextInt(500_001) - 250_000;
        int fraction = 1 + rng.nextInt(9999);
        return whole + "." + fraction;
    }

    private static String scalar(Random rng) {
        return switch (rng.nextInt(5)) {
            case 0 -> quote(asciiText(rng, 0, 20));
            case 1 -> integerLiteral(rng);
            case 2 -> floatLiteral(rng);
            case 3 -> (rng.nextBoolean()) ? "true" : "false";
            default -> "null";
        };
    }

    private static String value(Random rng, int depth) {
        if (depth >= 3) {
            return scalar(rng);
        }
        return switch (rng.nextInt(7)) {
            case 0 -> quote(asciiText(rng, 0, 20));
            case 1 -> integerLiteral(rng);
            case 2 -> floatLiteral(rng);
            case 3 -> (rng.nextBoolean()) ? "true" : "false";
            case 4 -> "null";
            case 5 -> array(rng, depth);
            default -> object(rng, depth);
        };
    }

    private static String array(Random rng, int depth) {
        int count = rng.nextInt(depth == 0 ? 6 : 4);
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(value(rng, depth + 1));
        }
        sb.append(']');
        return sb.toString();
    }

    private static String object(Random rng, int depth) {
        int count = rng.nextInt(depth == 0 ? 6 : 4);
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            String key = "k" + depth + "_" + i + "_" + asciiText(rng, 1, 6);
            sb.append(quote(key)).append(':').append(value(rng, depth + 1));
        }
        sb.append('}');
        return sb.toString();
    }

    /** The base documents plus generated ones, until the byte/count minimums are met. */
    private static List<String> documents() {
        List<String> docs = new ArrayList<>(List.of(
                "0", "-17", "3.125", "true", "false", "null", "\"alpha beta\"", "[]",
                "[1,true,\"x\"]", "{}", "{\"a\":1,\"b\":[2,3],\"c\":{\"d\":false}}"));
        int totalBytes = docs.stream().mapToInt(String::length).sum();

        Random rng = new Random(FIXED_SEED);
        while (docs.size() < MINIMUM_DOCUMENT_COUNT || totalBytes < MINIMUM_TOTAL_BYTES) {
            String doc = value(rng, 0);
            docs.add(doc);
            totalBytes += doc.length();
        }
        return docs;
    }

    private static List<String> wrapped(List<String> docs) {
        List<String> wrapped = new ArrayList<>(docs.size());
        for (int i = 0; i < docs.size(); i++) {
            wrapped.add("{\"id\":" + i + ",\"value\":" + docs.get(i) + "}");
        }
        return wrapped;
    }

    // ----------------------------------------------------------- input builders

    private static String whitespaceInput(List<String> docs) {
        String[] separators = {" ", "\n", "\r\n", "\t", " \n\t", "\r\t "};
        StringBuilder sb = new StringBuilder(" \n\t");
        for (int i = 0; i < docs.size(); i++) {
            sb.append(docs.get(i));
            if (i + 1 < docs.size()) {
                sb.append(separators[i % separators.length]);
            }
        }
        return sb.append("\n\t ").toString();
    }

    private static String jsonSequenceInput(List<String> docs) {
        StringBuilder sb = new StringBuilder();
        for (String doc : docs) {
            sb.append('\u001e').append(doc).append('\n');
        }
        return sb.toString();
    }

    private static String commaDelimitedInput(List<String> docs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < docs.size(); i++) {
            if (i > 0) {
                sb.append(i % 3 == 0 ? ",\n" : ", ");
            }
            sb.append(docs.get(i));
        }
        return sb.toString();
    }

    private static String commaDelimitedArrayInput(List<String> docs) {
        StringBuilder sb = new StringBuilder(" \t\n[");
        for (int i = 0; i < docs.size(); i++) {
            if (i > 0) {
                sb.append(i % 4 == 0 ? ",\n" : ", ");
            }
            sb.append(docs.get(i));
        }
        return sb.append("]\r\n").toString();
    }

    // ----------------------------------------------------------------- tests

    @Test
    void whitespaceDelimitedStreamMatchesExpectedDocuments() {
        verifyFormat(StreamFormat.WHITESPACE_DELIMITED,
                input -> whitespaceInput(wrapped(input)));
    }

    @Test
    void jsonSequenceStreamMatchesExpectedDocuments() {
        verifyFormat(StreamFormat.JSON_SEQUENCE,
                input -> jsonSequenceInput(wrapped(input)));
    }

    @Test
    void commaDelimitedStreamMatchesExpectedDocuments() {
        verifyFormat(StreamFormat.COMMA_DELIMITED,
                input -> commaDelimitedInput(wrapped(input)));
    }

    @Test
    void commaDelimitedArrayStreamMatchesExpectedDocuments() {
        verifyFormat(StreamFormat.COMMA_DELIMITED_ARRAY,
                input -> commaDelimitedArrayInput(wrapped(input)));
    }

    private interface InputBuilder {
        String build(List<String> documents);
    }

    private static void verifyFormat(StreamFormat format, InputBuilder builder) {
        List<String> expected = wrapped(documents());
        String text = builder.build(documents());
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);

        // The C++ test asserts the input is at least 4x the batch size, so documents straddle
        // several windows.
        assertTrue(raw.length > BATCH_SIZE * 4,
                "generated stream must be several batches long, was " + raw.length);

        try (DomParser parser = new DomParser()) {
            // Two passes over the same input must agree (parser reuse / re-iteration).
            for (int pass = 0; pass < 2; pass++) {
                int index = 0;
                try (DomDocumentStream stream = parser.parseMany(PaddedInput.of(raw).asView(), BATCH_SIZE, format)) {
                    for (DomElement doc : stream) {
                        assertTrue(index < expected.size(), "more documents than expected");
                        assertEquals(
                                canonicalize(expected.get(index)),
                                canonicalize(doc.minify()),
                                "document " + index + " differs for " + format);
                        index++;
                    }
                }
                assertEquals(expected.size(), index, "document count mismatch for " + format);
            }
        }
    }

    /** Strip stream artifacts, parse and re-minify, matching the C++ {@code canonicalize_document}. */
    private static String canonicalize(String text) {
        String cleaned = text.strip();
        // JSON sequence records are prefixed with the RS separator.
        while (cleaned.startsWith("\u001e")) {
            cleaned = cleaned.substring(1).strip();
        }
        try (DomParser parser = new DomParser()) {
            return parser.parse(cleaned).minify();
        } catch (org.simdjson.SimdjsonError parseError) {
            // Only a documented validation rejection maps to the C++ "PARSE_ERROR:" sentinel; a
            // real RuntimeException (NPE, ...) must propagate instead of being folded into it.
            return "PARSE_ERROR:" + cleaned;
        }
    }
}