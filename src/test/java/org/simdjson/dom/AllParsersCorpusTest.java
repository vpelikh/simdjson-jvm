package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.ErrorCode;
import org.simdjson.PaddedInput;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;
import org.simdjson.ondemand.JsonType;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Corpus-driven integration tests: every shipped {@code c++/jsonexamples} file is
 * parsed by every public parser entry point, plus malformed-JSON rejection and large /
 * deeply-nested input safety.
 *
 * <p>Complements {@link CorpusEndToEndTest} (round-trip / reverse iteration / cross-backend
 * canonical form) with an "all parsers on all files" sweep (port of the spirit of
 * {@code tests/dom/allparserscheckfile.cpp}) and the malformed-input / robustness checks the
 * issue asks for.
 */
class AllParsersCorpusTest {

    private static Path corpusDir() {
        return Path.of("c++", "jsonexamples");
    }

    private static boolean corpusAvailable() {
        return Files.isDirectory(corpusDir());
    }

    private static List<String> corpusJsonFiles() throws IOException {
        List<String> names = new ArrayList<>();
        try (var s = Files.list(corpusDir())) {
            s.filter(p -> p.toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .forEach(names::add);
        }
        return names;
    }

    // ------------------------------------------------------- all parsers, all files

    @Test
    @EnabledIf("corpusAvailable")
    void domParsesEveryCorpusFile() throws IOException {
        for (String name : corpusJsonFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            try (DomParser parser = new DomParser()) {
                DomElement root = parser.parse(PaddedInput.of(raw));
                // Serialize and reparse: the corpus files are all valid JSON, and the
                // serialization must round-trip byte-for-byte.
                String serialized = root.toJsonString();
                assertEquals(serialized, parser.parse(serialized).toJsonString(),
                        "DOM round-trip changed the document for " + name);
            }
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void onDemandParsesEveryCorpusFile() throws IOException {
        for (String name : corpusJsonFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(PaddedInput.of(raw).asView());
                // Every corpus file is a container (array/object); a scalar root would make the
                // member-count probe below meaningless, so pin the type first.
                JsonType type = doc.type();
                assertTrue(type == JsonType.ARRAY || type == JsonType.OBJECT,
                        "expected a container root for " + name + " but got " + type);
                // Member counting is type-gated exactly as in C++ (document::count_fields() starts
                // an object, array::count_elements() an array), so probe with the operation that
                // matches the root instead of forcing every file through the object path.
                long members = type == JsonType.OBJECT
                        ? doc.countFields()
                        : doc.getArray().countElements();
                assertTrue(members > 0, "expected at least one root member in " + name);
            } catch (RuntimeException e) {
                throw new AssertionError(name + ": " + e, e);
            }
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void ndjsonCorpusParsesAsADocumentStream() throws IOException {
        Path ndjson = corpusDir().resolve("amazon_cellphones.ndjson");
        assertTrue(Files.isRegularFile(ndjson), "expected amazon_cellphones.ndjson");
        byte[] raw = Files.readAllBytes(ndjson);

        long domCount = 0;
        try (DomParser parser = new DomParser();
             DomDocumentStream stream = parser.parseMany(raw, 100_000, StreamFormat.WHITESPACE_DELIMITED)) {
            for (DomElement doc : stream) {
                // Every document is an array of phone fields; index 5 is the numeric rating.
                doc.at(5);
                domCount++;
            }
        }

        long odCount = 0;
        try (OnDemandParser parser = new OnDemandParser()) {
            org.simdjson.ondemand.OnDemandDocumentStream stream =
                    parser.iterateMany(raw, 100_000, StreamFormat.WHITESPACE_DELIMITED);
            for (OnDemandDocument doc : stream) {
                doc.at(5);
                odCount++;
            }
        }

        assertTrue(domCount > 0, "no NDJSON documents parsed");
        assertEquals(domCount, odCount, "DOM and on-demand disagree on the NDJSON document count");
    }

    // ------------------------------------------------------------- malformed JSON

    @Test
    void domRejectsMalformedInput() {
        String[] malformed = {
                "{", "[", "}", "]", "{,}", "[,]", "{\"a\"}", "{\"a\":}", "{\"a\":1,}",
                "{'a':1}", "[1,2,", "{\"a\":[1,2,", "tru", "fals", "nul", "0123",
                "\"unterminated", "{\"a\":1}extra", "[1 2]", "{\"a\" 1}", "+1", ".5",
                "1.", "1e", "1e+", "--1", "[01]", "[truefalse]",
        };
        for (String json : malformed) {
            try (DomParser parser = new DomParser()) {
                assertThrows(SimdjsonError.class, () -> parser.parse(json), "should reject: " + json);
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                assertRejectedByOnDemand(json, () -> validateOnDemandFully(parser.iterate(json)));
            }
        }
    }

    /**
     * Assert that on-demand rejects {@code json}. The only tolerated outcomes are a
     * {@link SimdjsonError} (the documented rejection) or the iterator's documented
     * {@link java.util.NoSuchElementException}; any other RuntimeException (NPE,
     * IndexOutOfBounds, ...) is a bug and is rethrown so the test fails.
     */
    private static void assertRejectedByOnDemand(String json, Runnable action) {
        try {
            action.run();
            throw new AssertionError("on-demand should reject: " + json);
        } catch (SimdjsonError | java.util.NoSuchElementException expected) {
            // documented rejection
        }
    }

    /**
     * Exhaustively walks an on-demand document so any structural or lexical error surfaces. The
     * on-demand parser is lazy, so merely constructing the document can succeed for malformed
     * input.
     *
     * <p>Dispatch is on the document type: calling {@code getValue()} on a scalar-rooted document
     * throws {@link ErrorCode#SCALAR_DOCUMENT_AS_VALUE} for a perfectly valid scalar, which would
     * make a scalar rejection test vacuous.
     */
    private static void validateOnDemandFully(OnDemandDocument doc) {
        switch (doc.type()) {
            case ARRAY -> {
                for (var element : doc.getArray()) {
                    walkOnDemand(element);
                }
            }
            case OBJECT -> {
                for (var field : doc.getObject()) {
                    walkOnDemand(field.value());
                }
            }
            case STRING -> doc.getString();
            case NUMBER -> doc.getNumber();
            case BOOLEAN -> doc.getBool();
            case NULL -> doc.isNull();
            default -> throw new SimdjsonError(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT);
        }
    }

    private static void walkOnDemand(org.simdjson.ondemand.OnDemandValue value) {
        switch (value.type()) {
            case ARRAY -> {
                for (var element : value.getArray()) {
                    walkOnDemand(element);
                }
            }
            case OBJECT -> {
                for (var field : value.getObject()) {
                    walkOnDemand(field.value());
                }
            }
            case STRING -> value.getString();
            case NUMBER -> {
                try {
                    value.getInt64();
                } catch (SimdjsonError notAnInteger) {
                    value.getDouble();
                }
            }
            case BOOLEAN -> value.getBool();
            case NULL -> value.isNull();
            default -> {
                // UNKNOWN: on-demand's documented result for a bad token
            }
        }
    }

    @Test
    void domAcceptsWellFormedScalarsAndContainers() {
        String[] valid = {"0", "-0", "5e-324", "1.7976931348623157e308", "null", "true", "false",
                "\"\"", "[]", "{}", "[[]]", "{\"\":\"\"}"};
        for (String json : valid) {
            try (DomParser parser = new DomParser()) {
                parser.parse(json);
            }
        }
    }

    // ------------------------------------------------------- large / deep inputs

    @Test
    void deeplyNestedArraysRejectBeyondDepthLimitWithoutStackOverflow() {
        // Nest well past the default depth limit; the parser must report DEPTH_ERROR (or another
        // ErrorCode) rather than overflowing the stack.
        int depth = org.simdjson.internal.SimdjsonConstants.DEFAULT_MAX_DEPTH * 2;
        StringBuilder sb = new StringBuilder(depth + 1);
        sb.append("[".repeat(depth));
        for (int i = 0; i < depth; i++) {
            sb.append(']');
        }
        String json = sb.toString();

        try (DomParser parser = new DomParser()) {
            SimdjsonError error = assertThrows(SimdjsonError.class, () -> parser.parse(json));
            assertTrue(error.error().isError(), "expected a depth error, got " + error.error());
        }
    }

    @Test
    void deeplyNestedObjectsWithinLimitParse() {
        int depth = 64;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) {
            sb.append("{\"k\":");
        }
        sb.append("1");
        sb.append("}".repeat(depth));

        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(sb.toString());
            // Walk down to the innermost scalar.
            DomElement cur = root;
            for (int i = 0; i < depth; i++) {
                cur = cur.atKey("k");
            }
            assertEquals(1L, cur.getInt64());
        }
    }

    @Test
    void largeFlatArrayParsesWithBothBackends() {
        int n = 200_000;
        StringBuilder sb = new StringBuilder(n * 8);
        sb.append('[');
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(i);
        }
        sb.append(']');
        byte[] raw = sb.toString().getBytes(StandardCharsets.UTF_8);

        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(raw);
            assertEquals(n, root.getArray().size());
            assertEquals(0L, root.at(0).getInt64());
            assertEquals(n - 1L, root.at(n - 1).getInt64());
        }

        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(raw);
            long count = 0;
            long last = -1;
            for (var value : doc.getArray()) {
                last = value.getInt64();
                count++;
            }
            assertEquals(n, count);
            assertEquals(n - 1L, last);
        }
    }

    @Test
    void malformedRandomBytesNeverCrash() {
        // Random and structure-biased bytes are pushed through both backends, traversing any
        // accepted document to completion. The only tolerated outcome on malformed input is a
        // SimdjsonError; any other RuntimeException (NPE, IndexOutOfBounds, ...) is a genuine bug
        // and must fail the test rather than being swallowed.
        Random random = new Random(20240928L);
        byte[] structural = "{}[]\":,\\0123456789.eE+-truefalsnul \n\t".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 2000; i++) {
            int len = random.nextInt(64);
            byte[] bytes = new byte[len];
            if (i % 2 == 0) {
                random.nextBytes(bytes);
            } else {
                for (int k = 0; k < len; k++) {
                    bytes[k] = structural[random.nextInt(structural.length)];
                }
            }

            try (DomParser parser = new DomParser()) {
                try {
                    parser.parse(bytes).minify();
                } catch (SimdjsonError expected) {
                    // rejecting random garbage is fine
                }
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                try {
                    traverseOnDemand(parser.iterate(bytes));
                } catch (SimdjsonError expected) {
                    // rejecting random garbage is fine
                }
            }
        }
    }

    /** Walk an on-demand document fully so lazily-detected problems surface. */
    private static void traverseOnDemand(OnDemandDocument doc) {
        switch (doc.type()) {
            case ARRAY -> {
                for (var element : doc.getArray()) {
                    walkOnDemand(element);
                }
            }
            case OBJECT -> {
                for (var field : doc.getObject()) {
                    walkOnDemand(field.value());
                }
            }
            case STRING -> doc.getString();
            case NUMBER -> doc.getNumber();
            case BOOLEAN -> doc.getBool();
            case NULL -> doc.isNull();
            default -> {
                // UNKNOWN: on-demand's documented result for a bad token; nothing further to read
            }
        }
    }

    @Test
    void truncatedPrefixesOfValidJsonAreRejected() {
        String json = "{\"a\":[1,2,{\"b\":\"value\"}],\"c\":true,\"d\":null,\"e\":3.5}";
        byte[] full = json.getBytes(StandardCharsets.UTF_8);
        for (int len = 1; len < full.length; len++) {
            byte[] prefix = java.util.Arrays.copyOf(full, len);
            try (DomParser parser = new DomParser()) {
                SimdjsonError error = assertThrows(SimdjsonError.class, () -> parser.parse(prefix),
                        "truncated at " + len + " should fail");
                assertTrue(error.error().isError());
            }
        }
    }

    @Test
    void capacityErrorWhenDocumentExceedsParserCapacity() {
        String json = "{\"a\":12345678}";
        try (DomParser parser = new DomParser(4)) {
            SimdjsonError error = assertThrows(SimdjsonError.class, () -> parser.parse(json));
            assertEquals(ErrorCode.CAPACITY, error.error());
        }
    }
}