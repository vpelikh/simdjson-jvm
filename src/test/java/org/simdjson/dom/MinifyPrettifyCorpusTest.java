package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.PaddedInput;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Port of the top-level {@code c++/tests/minify_tests.cpp} and {@code prettify_tests.cpp}
 * "serialize, reparse, reserialize; the two must match" idea, driven over the shipped corpus.
 *
 * <p>These tests take a parsed document, serialize it three ways ({@code toJsonString},
 * {@code minify}, {@code prettify}), reparse each serialization and serialize it again, and
 * require the two passes to be byte-identical. Any lost or invented byte in the serializers
 * shows up as a mismatch.
 */
class MinifyPrettifyCorpusTest {

    private static Path corpusDir() {
        return Path.of("c++", "jsonexamples");
    }

    private static boolean corpusAvailable() {
        return Files.isDirectory(corpusDir());
    }

    private static List<String> corpusFiles() throws IOException {
        List<String> names = new ArrayList<>();
        try (var s = Files.list(corpusDir())) {
            s.filter(p -> p.toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .forEach(names::add);
        }
        return names;
    }

    @Test
    @EnabledIf("corpusAvailable")
    void everyCorpusDocumentSerializesIdempotently() throws IOException {
        List<String> names = corpusFiles();
        assertTrue(names.contains("twitter.json"), "expected the simdjson corpus in " + corpusDir());

        for (String name : names) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            String canonical;
            try (DomParser parser = new DomParser()) {
                canonical = parser.parse(PaddedInput.of(raw)).toJsonString();
            }

            assertIdempotent(raw, canonical, DomElement::toJsonString, "toJsonString", name);
            assertIdempotent(raw, canonical, DomElement::minify, "minify", name);
            assertIdempotent(raw, canonical, DomElement::prettify, "prettify", name);
        }
    }

    /**
     * Serialize the document, reparse the serialization with a fresh parser, serialize again with
     * the same serializer; the two outputs must be identical (port of the
     * {@code load_to_string/load_minify/load_prettify} helpers).
     *
     * <p>A separate parser is required for the reparse: a {@code DomParser} owns one document that
     * every {@code parse} call overwrites, so reusing it would make the original element alias the
     * reparsed one and the comparison below compare a value to itself.
     */
    private static void assertIdempotent(byte[] raw, String originalCanonical,
                                         java.util.function.Function<DomElement, String> serializer,
                                         String label, String name) {
        String first;
        try (DomParser parser = new DomParser()) {
            first = serializer.apply(parser.parse(PaddedInput.of(raw)));
        }

        String second;
        try (DomParser reparser = new DomParser()) {
            DomElement reparsed = reparser.parse(first);
            second = serializer.apply(reparsed);
            // Reparsing the serialization must not change the canonical serialization either.
            assertEquals(originalCanonical, reparsed.toJsonString(),
                    label + " changed the document for " + name);
        }

        assertEquals(first, second, label + " is not idempotent for " + name);
    }

    /**
     * The tree serializer's {@code minify()} must agree with the standalone flat minifier
     * ({@link org.simdjson.Simdjson#minify}) on the same source for the structural bytes, and the
     * result must reparse to the identical document.
     */
    @Test
    @EnabledIf("corpusAvailable")
    void treeMinifyAgreesWithFlatMinifier() throws IOException {
        for (String name : corpusFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            String flat = new String(raw, StandardCharsets.UTF_8);
            if (flat.contains("\\/") || flat.indexOf('\uFEFF') == 0) {
                continue; // flat minifier is byte-preserving; skip escaped-slash quirks
            }
            String flatMinified;
            try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
                java.lang.foreign.MemorySegment src = java.lang.foreign.MemorySegment.ofArray(raw);
                java.lang.foreign.MemorySegment dst = arena.allocate(raw.length + 64L);
                long written = org.simdjson.Simdjson.minify(src, raw.length, dst);
                flatMinified = new String(dst.asSlice(0, written).toArray(java.lang.foreign.ValueLayout.JAVA_BYTE),
                        StandardCharsets.UTF_8);
            }

            try (DomParser parser = new DomParser()) {
                DomElement root = parser.parse(PaddedInput.of(raw));
                String treeMinified = root.minify();
                assertEquals(flatMinified, treeMinified,
                        "flat and tree minify disagree for " + name);
                assertEquals(treeMinified, parser.parse(treeMinified).toJsonString(),
                        "minify output does not reparse to the same document for " + name);
            }
        }
    }
}