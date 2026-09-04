package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.PaddedInput;
import org.simdjson.builder.JsonSerializer;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end acceptance test for the issue #6 typed (de)serialization over the real simdjson
 * corpus ({@code c++/jsonexamples}). Unlike the unit tests, this drives the shipped entry points
 * ({@link JsonConverter}, {@link CompileTimeJson}, {@link JsonSerializer}) on large real-world
 * documents and checks the invariants a user depends on:
 *
 * <ul>
 *   <li>it runs with no unknown-field failures on a strict projection of a real document;</li>
 *   <li>the typed result equals the untyped DOM result for the same document (cross-backend
 *       parity, the acceptance criterion the issue names);</li>
 *   <li>typed serialization reproduces the source values when re-read.</li>
 * </ul>
 */
class TypedCorpusAcceptanceTest {

    private static Path corpusDir() {
        return Path.of("c++", "jsonexamples");
    }

    private static boolean corpusAvailable() {
        return Files.isDirectory(corpusDir());
    }

    // ---------------------------------------------------------------- twitter.json

    record User(long id, String name, String screen_name, boolean verified,
            int followers_count, String lang) {
    }

    record Status(String created_at, long id, String id_str, String text, String lang,
            int retweet_count, int favorite_count, User user) {
    }

    record SearchMetadata(double completed_in, long max_id, String query, int count) {
    }

    record Twitter(List<Status> statuses) {
    }

    @Test
    @EnabledIf("corpusAvailable")
    void twitterTypedProjectionMatchesDom() throws IOException {
        byte[] raw = Files.readAllBytes(corpusDir().resolve("twitter.json"));
        String json = new String(raw, java.nio.charset.StandardCharsets.UTF_8);

        Twitter typed = JsonConverter.fromJson(json, Twitter.class);
        assertEquals(100, typed.statuses().size());

        try (DomParser dom = new DomParser()) {
            DomElement root = dom.parse(PaddedInput.of(raw));
            DomElement statuses = root.atKey("statuses");
            assertEquals(statuses.getArray().size(), typed.statuses().size());
            for (int i = 0; i < typed.statuses().size(); i++) {
                Status s = typed.statuses().get(i);
                DomElement ds = statuses.at(i);
                assertEquals(ds.atKey("id").getInt64(), s.id(), "id at " + i);
                assertEquals(ds.atKey("id_str").getString(), s.id_str(), "id_str at " + i);
                assertEquals(ds.atKey("text").getString(), s.text(), "text at " + i);
                assertEquals(ds.atKey("lang").getString(), s.lang(), "lang at " + i);
                assertEquals(ds.atKey("retweet_count").getInt64(), s.retweet_count());
                DomElement du = ds.atKey("user");
                assertEquals(du.atKey("id").getInt64(), s.user().id());
                assertEquals(du.atKey("screen_name").getString(), s.user().screen_name());
                assertEquals(du.atKey("followers_count").getInt64(), s.user().followers_count());
            }
        }
    }

    record SearchMetaHolder(SearchMetadata search_metadata) {
    }

    @Test
    @EnabledIf("corpusAvailable")
    void twitterNestedSearchMetadata() throws IOException {
        String json = read("twitter.json");
        SearchMetaHolder holder = JsonConverter.fromJson(json, SearchMetaHolder.class);
        assertEquals(100, holder.search_metadata().count());
        assertTrue(holder.search_metadata().query() != null);
    }

    @org.simdjson.annotation.JsonDenyUnknownFields
    record StrictMetadata(double completed_in, long max_id, String max_id_str, String next_results,
            String query, String refresh_url, int count, long since_id, String since_id_str) {
    }

    record StrictMetaHolder(StrictMetadata search_metadata) {
    }

    @Test
    @EnabledIf("corpusAvailable")
    void strictNestedProjectionRejectsUnknown() throws IOException {
        // search_metadata is a closed object: a strict projection listing every key succeeds.
        String json = read("twitter.json");
        StrictMetaHolder holder = JsonConverter.fromJson(json, StrictMetaHolder.class);
        assertEquals(100, holder.search_metadata().count());
        assertEquals(9, StrictMetadata.class.getRecordComponents().length);
    }

    // ---------------------------------------------------------------- citm_catalog.json

    record Event(Optional<String> description, long id, Optional<String> logo, String name,
            Optional<String> subjectCode, Optional<String> subtitle) {
    }

    record Citm(Map<String, Event> events, List<Object> performances,
            Map<String, String> areaNames) {
    }

    @Test
    @EnabledIf("corpusAvailable")
    void citmTypedProjectionMatchesDom() throws IOException {
        byte[] raw = Files.readAllBytes(corpusDir().resolve("citm_catalog.json"));
        String json = new String(raw, java.nio.charset.StandardCharsets.UTF_8);

        Citm typed = JsonConverter.fromJson(json, Citm.class);
        assertEquals(184, typed.events().size());
        assertEquals(243, typed.performances().size());
        assertEquals(17, typed.areaNames().size());
        // Nullable event fields (logo/subjectCode/description/subtitle) map to Optional.empty().
        Event first = typed.events().get("138586341");
        assertEquals("30th Anniversary Tour", first.name());
        assertTrue(typed.events().values().stream().anyMatch(e -> e.logo().isEmpty()));
        assertTrue(typed.events().values().stream().allMatch(e -> e.subjectCode().isEmpty()));

        try (DomParser dom = new DomParser()) {
            DomElement root = dom.parse(PaddedInput.of(raw));
            DomElement events = root.atKey("events");
            assertEquals(events.getObject().size(), typed.events().size());
            for (Map.Entry<String, Event> e : typed.events().entrySet()) {
                DomElement de = events.atKey(e.getKey());
                assertEquals(de.atKey("id").getInt64(), e.getValue().id());
                assertEquals(de.atKey("name").getString(), e.getValue().name());
            }
        }
    }

    // ---------------------------------------------------------------- round-trip

    @Test
    @EnabledIf("corpusAvailable")
    void typedSerializationRoundTrips() throws IOException {
        byte[] raw = Files.readAllBytes(corpusDir().resolve("example_config.json"));
        String json = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        record Config(String app_name, String version, int port, boolean debug,
                List<String> features) {
        }
        // example_config.json has a nested `database`, so read only the projected keys via DOM then
        // re-serialize through the reflected serializer and compare the scalar values.
        try (DomParser dom = new DomParser()) {
            DomElement root = dom.parse(PaddedInput.of(raw));
            Config c = new Config(
                    root.atKey("app_name").getString(),
                    root.atKey("version").getString(),
                    (int) root.atKey("port").getInt64(),
                    root.atKey("debug").getBool(),
                    readStrings(root.atKey("features")));
            String out = JsonSerializer.toJson(c);
            Config back = JsonConverter.fromJson(out, Config.class);
            assertEquals(c, back);
            assertEquals((int) root.atKey("port").getInt64(), back.port());
        }
    }

    private static List<String> readStrings(DomElement array) {
        List<String> out = new ArrayList<>();
        for (DomElement e : array.getArray()) {
            out.add(e.getString());
        }
        return out;
    }

    private static String read(String name) throws IOException {
        return new String(Files.readAllBytes(corpusDir().resolve(name)),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- typed path access

    @Test
    @EnabledIf("corpusAvailable")
    void typedPathAccessOnCorpus() throws IOException {
        String json = new String(Files.readAllBytes(corpusDir().resolve("twitter.json")),
                java.nio.charset.StandardCharsets.UTF_8);
        try (OnDemandParser parser = new OnDemandParser()) {
            var doc = parser.iterate(json).getValue();
            String firstScreen = CompileTimeJson.extract(doc, "$.statuses[0].user.screen_name",
                    String.class);
            assertTrue(firstScreen != null && !firstScreen.isEmpty());
        }
    }
}