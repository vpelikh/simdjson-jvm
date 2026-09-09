package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.PaddedInput;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Port of {@code c++/tests/ondemand/ondemand_twitter_tests.cpp}: on-demand navigation over the
 * real {@code twitter.json} corpus, with the counts the C++ test hard-codes.
 *
 * <p>These exercise on-demand field lookup and streaming over a large document, including the
 * order-sensitive object iteration ({@code default_profile} must be read after {@code screen_name})
 * and the {@code entities.media[].sizes} nested object walk.
 */
class TwitterOnDemandCorpusTest {

    private static Path twitter() {
        return Path.of("c++", "jsonexamples", "twitter.json");
    }

    private static boolean corpusAvailable() {
        return Files.isRegularFile(twitter());
    }

    private static byte[] bytes() {
        try {
            return Files.readAllBytes(twitter());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void twitterCount() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(PaddedInput.of(bytes()).asView());
            assertEquals(100L, doc.atKey("search_metadata").atKey("count").getInt64());
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void twitterResultExample() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(PaddedInput.of(bytes()).asView());
            int count = 0;
            for (OnDemandValue tweet : doc.atKey("statuses").getArray()) {
                OnDemandObject t = tweet.getObject();
                t.atKey("id").getInt64();
                t.atKey("text").getString();
                t.atKey("user").atKey("screen_name").getString();
                t.atKey("retweet_count").getInt64();
                t.atKey("favorite_count").getInt64();
                count++;
            }
            assertEquals(100, count);
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void twitterDefaultProfileCount() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(PaddedInput.of(bytes()).asView());
            Set<String> defaultUsers = new HashSet<>();
            for (OnDemandValue tweet : doc.atKey("statuses").getArray()) {
                OnDemandObject user = tweet.getObject().atKey("user").getObject();
                // Read screen_name before default_profile (object order matters on demand).
                String screenName = user.atKey("screen_name").getString();
                if (user.atKey("default_profile").getBool()) {
                    defaultUsers.add(screenName);
                }
            }
            assertEquals(86, defaultUsers.size());
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void twitterImageSizesCount() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(PaddedInput.of(bytes()).asView());
            Set<String> imageSizes = new HashSet<>();
            for (OnDemandValue tweet : doc.atKey("statuses").getArray()) {
                OnDemandValue mediaValue;
                try {
                    // Not every tweet has entities.media (the C++ test guards on media.error()).
                    mediaValue = tweet.getObject().atKey("entities").atKey("media");
                } catch (org.simdjson.SimdjsonError absent) {
                    continue;
                }
                if (mediaValue.type() == JsonType.ARRAY) {
                    for (OnDemandValue image : mediaValue.getArray()) {
                        OnDemandObject imageObj = image.getObject();
                        imageObj.atKey("id").getInt64();
                        imageObj.atKey("id_str").getString();
                        for (OnDemandField size : imageObj.atKey("sizes").getObject()) {
                            size.unescapedKey();
                            // Bind the field's object once and read both keys from it:
                            // on-demand cursors are single-use, so a second getObject()
                            // on the same value would restart the walk and fail.
                            OnDemandObject dimensions = size.value().getObject();
                            long w = dimensions.atKey("w").getInt64();
                            long h = dimensions.atKey("h").getInt64();
                            imageSizes.add(w + "x" + h);
                        }
                    }
                }
            }
            assertEquals(15, imageSizes.size());
        }
    }

    @Test
    @EnabledIf("corpusAvailable")
    void twitterStatusesAreStreamedAsObjects() {
        // Stepping through the statuses array emulates the C++ `for (ondemand::object tweet : ...)`.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(PaddedInput.of(bytes()).asView());
            long lastId = -1;
            int count = 0;
            for (OnDemandValue tweet : doc.atKey("statuses").getArray()) {
                OnDemandObject obj = tweet.getObject();
                lastId = obj.atKey("id").getInt64();
                count++;
            }
            assertEquals(100, count);
            assertTrue(lastId > 0);
        }
    }
}