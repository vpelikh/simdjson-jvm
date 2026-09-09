package org.simdjson.examples;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.ErrorCode;
import org.simdjson.PaddedInput;
import org.simdjson.PaddedString;
import org.simdjson.SimdjsonError;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.ElementType;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Port of {@code c++/examples/quickstart/} as runnable smoke tests.
 *
 * <p>Each C++ example is a {@code main()} that loads {@code twitter.json} and prints one value;
 * the build glue ({@code Makefile}, {@code CMakeLists.txt}, {@code add_quickstart_test.cmake})
 * is not ported. Here every example's logic runs as an assertion against the shipped corpus
 * instead of printing, covering both the exceptions ({@code quickstart}, {@code quickstart2},
 * {@code quickstart_ondemand}) and no-exceptions ({@code *_noexceptions}) variants.
 *
 * <p>These are the first thing a new user runs, so they exercise the documented public entry
 * points end to end: {@code parse}/{@code load}, key/array navigation and error handling.
 */
class QuickstartExamplesTest {

    private static Path twitter() {
        return Path.of("c++", "jsonexamples", "twitter.json");
    }

    private static boolean corpusAvailable() {
        return Files.isRegularFile(twitter());
    }

    private static byte[] twitterBytes() {
        try {
            return Files.readAllBytes(twitter());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // -------------------------------------------------- quickstart.cpp (exceptions)

    @Test
    @EnabledIf("corpusAvailable")
    void quickstartPrintsSearchMetadataCount() {
        // dom::parser parser; element tweets = parser.load("twitter.json");
        // std::cout << tweets["search_metadata"]["count"];
        try (DomParser parser = new DomParser()) {
            DomElement tweets = parser.parse(PaddedInput.of(twitterBytes()));
            long count = tweets.atKey("search_metadata").atKey("count").getInt64();
            assertEquals(100L, count);
        }
    }

    // ------------------------------------------------- quickstart2.cpp (exceptions)

    @Test
    @EnabledIf("corpusAvailable")
    void quickstart2ReadsFirstTweetId() {
        // tweets["statuses"].at(0)["id"]
        try (DomParser parser = new DomParser()) {
            DomElement tweets = parser.parse(PaddedInput.of(twitterBytes()));
            long id = tweets.atKey("statuses").at(0).atKey("id").getInt64();
            assertEquals(505874924095815681L, id);
        }
    }

    // ------------------------------------------------- quickstart_ondemand.cpp

    @Test
    @EnabledIf("corpusAvailable")
    void quickstartOnDemandReadsCount() {
        // ondemand::parser parser; document tweets = parser.iterate(json);
        // uint64_t(tweets["search_metadata"]["count"])
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument tweets = parser.iterate(PaddedInput.of(twitterBytes()).asView());
            long count = tweets.atKey("search_metadata").atKey("count").getInt64();
            assertEquals(100L, count);
        }
    }

    // ------------------------------------- quickstart_noexceptions.cpp (error codes)

    @Test
    @EnabledIf("corpusAvailable")
    void quickstartNoExceptionsUsesErrorHandling() {
        // The no-exceptions variant checks the error code and returns EXIT_FAILURE on failure.
        try (DomParser parser = new DomParser()) {
            DomElement tweets = parser.parse(PaddedInput.of(twitterBytes()));
            DomElement res = tweets.atKey("search_metadata").atKey("count");
            assertEquals(ElementType.INT64, res.type());
            assertEquals(100L, res.getInt64());
        }
    }

    // ------------------------------------------------- quickstart2_noexceptions.cpp

    @Test
    @EnabledIf("corpusAvailable")
    void quickstart2NoExceptionsReadsId() {
        try (DomParser parser = new DomParser()) {
            DomElement tweets = parser.parse(PaddedInput.of(twitterBytes()));
            long identifier = tweets.atKey("statuses").at(0).atKey("id").getInt64();
            assertEquals(505874924095815681L, identifier);
        }
    }

    // ---------------------------------------- quickstart_ondemand_noexceptions.cpp

    @Test
    @EnabledIf("corpusAvailable")
    void quickstartOnDemandNoExceptionsReadsCount() {
        try (PaddedString json = PaddedString.load(twitter());
             OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument tweets = parser.iterate(json.view());
            long count = tweets.atKey("search_metadata").atKey("count").getInt64();
            assertEquals(100L, count);
        }
    }

    // ------------------------------------------------------------- error paths

    @Test
    void missingFileReportsIoError() {
        // Mirrors the examples' failure branch for an unreadable/missing input.
        SimdjsonError error = assertThrows(SimdjsonError.class,
                () -> PaddedString.load(Path.of("this_file_does_not_exist.json")));
        assertEquals(ErrorCode.IO_ERROR, error.error());
    }
}