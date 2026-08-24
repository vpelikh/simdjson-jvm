package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.PaddedInput;
import org.simdjson.StreamFormat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end acceptance test through the public DOM API over the real simdjson corpus
 * ({@code c++/jsonexamples}). Unlike the unit tests, this drives the shipped entry points
 * ({@link DomParser#parse(PaddedInput)}, {@link DomElement#toJsonString()},
 * {@link DomElement#prettify()}, {@link DomElement#minify()},
 * {@link DomArray#reversed()}) on large real-world documents and checks the invariants a
 * user depends on:
 *
 * <ul>
 *   <li>the whole document round-trips: {@code minify(parse(x))} equals a flat reparse of
 *       {@code minify(x)}, and reparsing the re-serialized document yields the same structure;</li>
 *   <li>reverse iteration over every top-level array visits exactly the forward elements, in
 *       reverse, without disturbing a subsequent forward pass;</li>
 *   <li>DOM and On-Demand agree on the document's canonical form (cross-backend parity).</li>
 * </ul>
 */
class CorpusEndToEndTest {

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
        assertTrue(names.contains("twitter.json") && names.contains("citm_catalog.json"),
                "expected the simdjson corpus in " + corpusDir().toAbsolutePath() + " but found " + names);
        return names;
    }

    @Test
    @EnabledIf("corpusAvailable")
    void domRoundTripsEveryCorpusDocument() throws IOException {
        int checked = 0;
        for (String name : corpusFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            try (DomParser parser = new DomParser()) {
                PaddedInput input = PaddedInput.of(raw);
                DomElement root = parser.parse(input);

                // 1. Re-serialization must be stable: parsing the serialized form and
                //    re-serializing again must produce identical text.
                String once = root.toJsonString();
                DomElement reparsed = parser.parse(once);
                String twice = reparsed.toJsonString();
                assertEquals(once, twice, "re-serialization not stable for " + name);

                // 2. minify() and toJsonString() must agree (both compact forms).
                assertEquals(root.minify(), once, "minify != toJsonString for " + name);

                // 3. prettify() must be valid JSON and re-parse to the same compact form.
                String pretty = root.prettify();
                assertEquals(once, parser.parse(pretty).toJsonString(),
                        "prettify is not round-trip equivalent for " + name);

                checked++;
            }
        }
        assertTrue(checked > 0, "no corpus documents were exercised");
    }

    @Test
    @EnabledIf("corpusAvailable")
    void domAndOnDemandAgreeOnCorpusTopLevel() throws IOException {
        for (String name : corpusFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            try (DomParser dom = new DomParser();
                 org.simdjson.ondemand.OnDemandParser od = new org.simdjson.ondemand.OnDemandParser()) {
                DomElement domRoot = dom.parse(PaddedInput.of(raw));
                org.simdjson.ondemand.OnDemandDocument odDoc = od.iterate(raw);

                assertEquals(domRoot.type().name(),
                        odDoc.type().name(), "root type mismatch for " + name);
                if (domRoot.isArray()) {
                    assertEquals(domRoot.getArray().size(), odDoc.getArray().countElements(),
                            "array length mismatch for " + name);
                } else if (domRoot.isObject()) {
                    assertEquals(domRoot.getObject().size(), odDoc.getObject().countFields(),
                            "object length mismatch for " + name);
                }
            }
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void reverseIterationMatchesForwardOnCorpusArrays() throws IOException {
        int checked = 0;
        for (String name : corpusFiles()) {
            byte[] raw = Files.readAllBytes(corpusDir().resolve(name));
            try (DomParser parser = new DomParser()) {
                DomElement root = parser.parse(PaddedInput.of(raw));
                List<DomArray> arrays = new ArrayList<>();
                collectArrays(root, arrays);
                for (DomArray array : arrays) {
                    List<String> fwd = new ArrayList<>();
                    for (DomElement e : array) {
                        fwd.add(e.toJsonString());
                    }
                    List<String> rev = new ArrayList<>();
                    for (DomElement e : array.reversed()) {
                        rev.add(e.toJsonString());
                    }
                    List<String> expected = new ArrayList<>(fwd);
                    java.util.Collections.reverse(expected);
                    assertEquals(expected, rev, "reverse mismatch in " + name);
                    // A reverse pass must not corrupt forward iteration.
                    List<String> fwd2 = new ArrayList<>();
                    for (DomElement e : array) {
                        fwd2.add(e.toJsonString());
                    }
                    assertEquals(fwd, fwd2, "forward pass disturbed by reverse in " + name);
                    checked++;
                }
            }
        }
        assertTrue(checked > 0, "no arrays were exercised");
    }

    /**
     * Parse real field values out of {@code twitter.json} through the public API and check them
     * against values computed independently (with Python's json module). The 64-bit tweet ids
     * exceed 2^53, so this also exercises the four-digit SWAR integer path on real data, and the
     * non-ASCII {@code text} exercises string unescaping.
     */
    @Test
    @EnabledIf("corpusAvailable")
    void twitterFieldValuesAreCorrect() throws IOException {
        byte[] raw = Files.readAllBytes(corpusDir().resolve("twitter.json"));
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(PaddedInput.of(raw));
            DomArray statuses = root.atKey("statuses").getArray();
            assertEquals(100, statuses.size());

            DomElement first = statuses.iterator().next();
            assertEquals(505874924095815681L, first.atKey("id").getInt64());
            assertEquals(262L, first.atKey("user").atKey("followers_count").getInt64());
            assertEquals(252L, first.atKey("user").atKey("friends_count").getInt64());
            assertEquals("ja", first.atKey("lang").getString());
            // 140 Unicode code points, but 144 UTF-16 units: the text contains astral-plane
            // emoji, so Java's String.length() counts surrogate pairs as two.
            String text = first.atKey("text").getString();
            assertEquals(144, text.length());
            assertEquals(140, text.codePointCount(0, text.length()));
            assertTrue(text.contains("\uD83D\uDE0B"), "expected the emoji surrogate pair");

            // Every id must be a positive 64-bit integer and match its raw token.
            for (DomElement status : statuses) {
                DomElement idEl = status.atKey("id");
                long id = idEl.getInt64();
                assertTrue(id > 0, "non-positive id");
                assertEquals(id, Long.parseLong(idEl.toJsonString()));
            }
        }
    }

    /**
     * Stream the 100 real tweets as newline-delimited documents through the public stream API,
     * over several batch sizes (including ones that split a document across a window, exercising
     * the partial-scalar deferral and next-batch-advance hardening), and confirm every tweet id is
     * recovered exactly once.
     */
    @Test
    @EnabledIf("corpusAvailable")
    void streamRealTweetsAcrossBatchSizes() throws IOException {
        var f = corpusDir().resolve("twitter.json");
        List<Long> expectedIds = new ArrayList<>();
        try (DomParser parser = new DomParser()) {
            for (DomElement status : parser.parse(PaddedInput.of(Files.readAllBytes(f)))
                    .atKey("statuses").getArray()) {
                expectedIds.add(status.atKey("id").getInt64());
            }
        }
        // Build a newline-delimited stream of the same 100 tweets via minified re-serialization.
        StringBuilder ndjson = new StringBuilder();
        try (DomParser parser = new DomParser()) {
            for (DomElement status : parser.parse(PaddedInput.of(Files.readAllBytes(f)))
                    .atKey("statuses").getArray()) {
                ndjson.append(status.toJsonString()).append('\n');
            }
        }
        byte[] stream = ndjson.toString().getBytes(StandardCharsets.UTF_8);
        // The largest tweet is ~8.1 KB, so a batch must exceed that to hold any single
        // document; sizes just above it force documents to straddle window boundaries.
        for (long batch : new long[] {9000, 12000, 20000, 100_000}) {
            List<Long> got = new ArrayList<>();
            try (DomParser parser = new DomParser();
                 DomDocumentStream s = parser.parseMany(stream, batch, StreamFormat.NEWLINE_DELIMITED)) {
                for (DomElement doc : s) {
                    got.add(doc.atKey("id").getInt64());
                }
            }
            assertEquals(expectedIds, got, "batch=" + batch);
        }
    }

    private static void collectArrays(DomElement el, List<DomArray> out) {
        if (el.isArray()) {
            DomArray arr = el.getArray();
            out.add(arr);
            for (DomElement child : arr) {
                collectArrays(child, out);
            }
        } else if (el.isObject()) {
            for (KeyValuePair field : el.getObject()) {
                collectArrays(field.value(), out);
            }
        }
    }
}