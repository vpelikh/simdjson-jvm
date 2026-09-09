package org.simdjson.dom;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.PaddedInput;
import org.simdjson.internal.SimdArchitecture;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cross-validation between the two stage-1 character-classification kernels:
 * "parse the same JSON with both vector and scalar backends, compare DomDocument output".
 *
 * <p>This port has a single Vector API backend, but that backend dispatches to one of two
 * character classifiers selected at runtime by {@link SimdArchitecture}: the arm64 kernel
 * (which treats a trailing {@code 0xFF} byte as an operator) and the x86/westmere/haswell
 * kernel (which folds form-feed/SUB into operators instead). The two must agree on every real
 * document, so each corpus file is parsed under both classifiers and the resulting canonical
 * serialization is required to be identical. A disagreement means the classifier changed the
 * structural index (a latent bug on one host architecture).
 */
class BackendCrossValidationTest {

    @AfterEach
    void restoreArchitecture() {
        SimdArchitecture.restoreDefault();
    }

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

    @Test
    @EnabledIf("corpusAvailable")
    void bothClassifiersYieldIdenticalDomOutput() throws IOException {
        for (String name : corpusJsonFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            String arm64 = parseUnderClassifier(raw, true);
            String x86 = parseUnderClassifier(raw, false);
            assertEquals(x86, arm64, "classifier divergence on " + name);
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void bothClassifiersYieldIdenticalOnDemandOutput() throws IOException {
        for (String name : corpusJsonFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            String arm64 = iterateUnderClassifier(raw, true);
            String x86 = iterateUnderClassifier(raw, false);
            assertEquals(x86, arm64, "on-demand classifier divergence on " + name);
        }
    }

    @Test
    void bothClassifiersAgreeOnAdversarialDocuments() {
        // Documents that exercise 0x0C (form feed), 0x1A (SUB) and 0xFF, the bytes the two
        // classifiers treat differently.
        String[] docs = {
                "{\"a\":1}",
                "[\f1,\f2]",                 // form feed as whitespace (valid JSON ws)
                "\"a\u001ab\"",              // SUB inside a string (must stay scalar)
                "\"\\u00ff\"",               // escaped 0xFF stays a string
                "{\"x\":\"\\u001a\\u000c\"}",
                "[\"a\",\"b\",\"c\"]",
                "\u000c",                     // a bare form feed
                "\"a\u000cb\"",               // form feed inside a string
        };
        for (String doc : docs) {
            byte[] bytes = doc.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            // Each classifier is evaluated independently: the outcome (serialization or the
            // rejection) must be identical. An AssertionError raised by the arm64 branch must
            // not be swallowed by an overly broad catch.
            Outcome arm64 = evaluate(bytes, true);
            Outcome x86 = evaluate(bytes, false);
            assertEquals(x86, arm64, "classifier divergence on: " + describe(doc));
        }
    }

    private record Outcome(boolean parsed, String canonical) {
        static Outcome accepted(String canonical) {
            return new Outcome(true, canonical);
        }

        static Outcome rejected(String message) {
            return new Outcome(false, message);
        }
    }

    private static Outcome evaluate(byte[] raw, boolean arm64) {
        try {
            return Outcome.accepted(parseUnderClassifier(raw, arm64));
        } catch (org.simdjson.SimdjsonError rejected) {
            // A validation rejection is a SimdjsonError. Any other RuntimeException (NPE,
            // IndexOutOfBounds, ...) is a bug and must propagate, not be recorded as a
            // (matching) rejection on both classifiers.
            return Outcome.rejected(rejected.error().name());
        }
    }

    private static String describe(String doc) {
        StringBuilder sb = new StringBuilder(doc.length() * 4);
        for (int i = 0; i < doc.length(); i++) {
            char c = doc.charAt(i);
            if (c < 0x20 || c == 0xFF) {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String parseUnderClassifier(byte[] raw, boolean arm64) {
        SimdArchitecture.withOverride(() -> arm64);
        try (DomParser parser = new DomParser()) {
            return parser.parse(PaddedInput.of(raw)).toJsonString();
        } finally {
            SimdArchitecture.restoreDefault();
        }
    }

    private static String iterateUnderClassifier(byte[] raw, boolean arm64) {
        SimdArchitecture.withOverride(() -> arm64);
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(PaddedInput.of(raw).asView());
            StringBuilder sb = new StringBuilder();
            walk(doc, sb);
            return sb.toString();
        } finally {
            SimdArchitecture.restoreDefault();
        }
    }

    private static void walk(OnDemandDocument doc, StringBuilder out) {
        // Dispatch on the document's own type: for a scalar root, getValue() reports
        // SCALAR_DOCUMENT_AS_VALUE, so the typed document getters must be used instead.
        switch (doc.type()) {
            case ARRAY -> {
                for (var element : doc.getArray()) {
                    walkValue(element, out);
                }
            }
            case OBJECT -> {
                for (var field : doc.getObject()) {
                    out.append('"').append(field.unescapedKey()).append("\":");
                    walkValue(field.value(), out);
                    out.append(',');
                }
            }
            case STRING -> out.append('"').append(doc.getString()).append('"');
            case NUMBER -> out.append(doc.getNumber());
            case BOOLEAN -> out.append(doc.getBool());
            case NULL -> out.append("null");
            default -> out.append('?');
        }
    }

    private static void walkValue(org.simdjson.ondemand.OnDemandValue value, StringBuilder out) {
        switch (value.type()) {
            case ARRAY -> {
                out.append('[');
                for (var element : value.getArray()) {
                    walkValue(element, out);
                    out.append(',');
                }
                out.append(']');
            }
            case OBJECT -> {
                out.append('{');
                for (var field : value.getObject()) {
                    out.append('"').append(field.unescapedKey()).append("\":");
                    walkValue(field.value(), out);
                    out.append(',');
                }
                out.append('}');
            }
            default -> out.append(value.rawJsonToken());
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void bothClassifiersAgreeOnEveryCorpusFileWithOnDemandCounts() throws IOException {
        for (String name : corpusJsonFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            long arm = countUnderClassifier(raw, true);
            long x86 = countUnderClassifier(raw, false);
            assertEquals(x86, arm, "on-demand count divergence on " + name);
            // Every shipped corpus file is a non-empty container, so the count must be positive;
            // this guards against both classifiers silently returning 0.
            assertTrue(arm > 0, "expected a positive count for " + name + ", got " + arm);
        }
    }

    private static long countUnderClassifier(byte[] raw, boolean arm64) {
        SimdArchitecture.withOverride(() -> arm64);
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(PaddedInput.of(raw).asView());
            return switch (doc.type()) {
                case ARRAY -> doc.getArray().countElements();
                case OBJECT -> doc.getObject().countFields();
                default -> 1;
            };
        } finally {
            SimdArchitecture.restoreDefault();
        }
    }
}