package org.simdjson.benchmark;

import org.junit.jupiter.api.Test;
import org.simdjson.benchmark.harness.BenchmarkData;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the benchmark corpus plumbing (the port of {@code json_benchmark/constants.h} and the
 * CMake data-dir setup).
 */
class BenchmarkDataTest {

    @Test
    void resolvesShippedCorpus() {
        // These files ship under c++/jsonexamples, so they must resolve without downloading.
        // (Downloaded-only files such as numbers.json are exercised by the JMH benchmarks, whose
        // tasks depend on downloadBenchmarkData.)
        for (String name : new String[]{
                BenchmarkData.TWITTER_JSON,
                BenchmarkData.AMAZON_CELLPHONES_NDJSON,
                BenchmarkData.CITM_CATALOG_JSON}) {
            Path path = BenchmarkData.resolve(name);
            assertTrue(Files.isRegularFile(path), () -> "missing corpus file: " + name);
            assertTrue(Files.isReadable(path), () -> "unreadable corpus file: " + name);
        }
    }

    @Test
    void loadBytesReturnsContent() {
        byte[] bytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        assertTrue(bytes.length > 1000, "twitter.json should be non-trivial");
        assertEquals('{', bytes[0] & 0xFF);
    }

    @Test
    void loadStringMatchesBytes() {
        // twitter.json ships with the repo, so this needs no download.
        String loaded = BenchmarkData.loadString(BenchmarkData.TWITTER_JSON);
        assertNotNull(loaded);
        assertTrue(loaded.startsWith("{"), "twitter.json should be a JSON object");
        assertEquals(loaded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON).length);
    }

    @Test
    void unknownFileThrows() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> BenchmarkData.resolve("definitely-not-a-real-file.json"));
    }
}