package org.simdjson.dom;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Canary that the shipped JSON corpus ({@code c++/jsonexamples}) is actually present.
 *
 * <p>Most corpus-driven tests in this suite are annotated {@code @EnabledIf("corpusAvailable")}
 * so they skip cleanly on a checkout without the {@code c++} submodule. That convenience has a
 * sharp edge: if the corpus is missing, those tests do not fail, they silently test nothing, and a
 * CI run could report green while exercising none of the real-world data. This single test turns
 * that misconfiguration into a loud failure.
 *
 * <p>Set {@code -Dsimdjson.corpus.optional=true} (or {@code SIMDJSON_CORPUS_OPTIONAL=1}) to opt
 * out in an environment that deliberately has no corpus; CI checks out the submodule
 * ({@code submodules: recursive}) and therefore must not opt out.
 */
class CorpusPresenceTest {

    private static final Path CORPUS_DIR = Path.of("c++", "jsonexamples");

    private static boolean optional() {
        return Boolean.parseBoolean(System.getProperty("simdjson.corpus.optional", "false"))
                || Boolean.parseBoolean(System.getenv().getOrDefault("SIMDJSON_CORPUS_OPTIONAL", "false"));
    }

    @Test
    void corpusIsPresent() {
        if (optional()) {
            return;
        }

        assertTrue(Files.isDirectory(CORPUS_DIR),
                "the JSON corpus " + CORPUS_DIR.toAbsolutePath() + " is missing. The corpus-driven "
                        + "integration tests would silently pass without testing anything. Check out "
                        + "the submodule (`git submodule update --init c++`) or set "
                        + "-Dsimdjson.corpus.optional=true to skip on purpose.");

        for (String required : new String[]{"twitter.json", "citm_catalog.json",
                "amazon_cellphones.ndjson", "example_config.json"}) {
            Path file = CORPUS_DIR.resolve(required);
            assertTrue(Files.isRegularFile(file) && size(file) > 0,
                    "corpus file " + file + " is missing or empty");
        }
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (java.io.IOException e) {
            return -1;
        }
    }
}