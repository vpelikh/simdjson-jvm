package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.annotation.CaseStyle;
import org.simdjson.annotation.JsonAlias;
import org.simdjson.annotation.JsonDefaultValue;
import org.simdjson.annotation.JsonDenyUnknownFields;
import org.simdjson.annotation.JsonFlatten;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;
import org.simdjson.annotation.JsonNaming;
import org.simdjson.annotation.JsonTransparent;
import org.simdjson.builder.JsonSerializer;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the {@code annotations.h} port (issue #6): every C++ binding annotation mapped to its
 * Java counterpart, round-tripped through {@link JsonConverter} and {@link JsonSerializer}.
 */
class AnnotationBindingTest {

    // ---------------------------------------------------------------- @JsonName + @JsonAlias

    record Aliased(@JsonAlias({"userName", "login"}) String user_name, int age) {
    }

    @Test
    void aliasAcceptsEveryName() {
        assertEquals(new Aliased("a", 1), JsonConverter.fromJson("{\"user_name\":\"a\",\"age\":1}", Aliased.class));
        assertEquals(new Aliased("a", 1), JsonConverter.fromJson("{\"userName\":\"a\",\"age\":1}", Aliased.class));
        assertEquals(new Aliased("a", 1), JsonConverter.fromJson("{\"login\":\"a\",\"age\":1}", Aliased.class));
    }

    // ---------------------------------------------------------------- skip family

    record OneWay(String name,
            @JsonIgnore(deserialize = false) String password,
            @JsonIgnore(serialize = false) int computed) {
    }

    @Test
    void skipSerializingAndDeserializing() {
        OneWay v = JsonConverter.fromJson(
                "{\"name\":\"n\",\"password\":\"secret\",\"computed\":99}", OneWay.class);
        assertEquals("n", v.name());
        // @JsonIgnore(deserialize = false): deserialized normally, never serialized.
        assertEquals("secret", v.password());
        // @JsonIgnore(serialize = false): serialized normally, never deserialized (keeps default).
        assertEquals(0, v.computed());

        String json = JsonSerializer.toJson(new OneWay("n", "secret", 7));
        assertTrue(json.contains("\"name\""), json);
        assertTrue(json.contains("\"computed\""), json);
        assertTrue(!json.contains("password"), "password must not be serialized: " + json);
    }

    // ---------------------------------------------------------------- @JsonNaming

    @JsonNaming(CaseStyle.CAMEL_CASE)
    record CamelCase(String first_name, int user_id, @JsonName("KEEP") int explicit_name) {
    }

    @Test
    void renameAllCamelCase() {
        String json = JsonSerializer.toJson(new CamelCase("a", 2, 3));
        assertTrue(json.contains("\"firstName\""), json);
        assertTrue(json.contains("\"userId\""), json);
        assertTrue(json.contains("\"KEEP\""), json);
        CamelCase back = JsonConverter.fromJson("{\"firstName\":\"a\",\"userId\":2,\"KEEP\":3}",
                CamelCase.class);
        assertEquals(new CamelCase("a", 2, 3), back);
    }

    @JsonNaming(CaseStyle.SCREAMING_KEBAB_CASE)
    record ScreamingKebab(int max_retry_count) {
    }

    @Test
    void renameAllScreamingKebab() {
        assertEquals("{\"MAX-RETRY-COUNT\":5}",
                JsonSerializer.toJson(new ScreamingKebab(5)));
        assertEquals(new ScreamingKebab(5),
                JsonConverter.fromJson("{\"MAX-RETRY-COUNT\":5}", ScreamingKebab.class));
    }

    @JsonNaming(CaseStyle.SNAKE_CASE)
    record Snake(String firstName, int HTTPStatus) {
    }

    @Test
    void renameAllSnakeHandlesAcronyms() {
        String json = JsonSerializer.toJson(new Snake("a", 1));
        assertTrue(json.contains("\"first_name\""), json);
        assertTrue(json.contains("\"http_status\""), json);
    }

    // ---------------------------------------------------------------- @JsonDefaultValue

    record Settings(@JsonDefaultValue int port, @JsonDefaultValue List<String> tags, String host) {
    }

    @Test
    void defaultValueOnMembers() {
        Settings s = JsonConverter.fromJson("{\"host\":\"h\"}", Settings.class);
        assertEquals(0, s.port());
        assertEquals(List.of(), s.tags());
        assertEquals("h", s.host());
    }

    @JsonDefaultValue
    record AllDefaulted(String host, int port) {
    }

    @Test
    void defaultValueOnType() {
        AllDefaulted a = JsonConverter.fromJson("{}", AllDefaulted.class);
        assertEquals(null, a.host());
        assertEquals(0, a.port());
    }

    record ConcreteContainers(@JsonDefaultValue java.util.ArrayList<String> list,
            @JsonDefaultValue java.util.HashMap<String, Integer> map) {
    }

    @Test
    void defaultValueOnConcreteContainers() {
        // A defaulted member declared as a concrete container subtype must default to a fresh empty
        // container, exactly like the interface-typed case, not to null.
        ConcreteContainers c = JsonConverter.fromJson("{}", ConcreteContainers.class);
        assertEquals(List.of(), c.list());
        assertEquals(Map.of(), c.map());
        // Distinct deserializations must not share one mutable default instance.
        ConcreteContainers d = JsonConverter.fromJson("{}", ConcreteContainers.class);
        assertTrue(c.list() != d.list());
    }

    // ---------------------------------------------------------------- @JsonDenyUnknownFields

    @JsonDenyUnknownFields
    record Strict(String name, int age) {
    }

    @Test
    void denyUnknownFields() {
        assertEquals(new Strict("n", 3), JsonConverter.fromJson("{\"name\":\"n\",\"age\":3}", Strict.class));
        SimdjsonError e = assertThrows(SimdjsonError.class,
                () -> JsonConverter.fromJson("{\"name\":\"n\",\"age\":3,\"extra\":1}", Strict.class));
        assertEquals(ErrorCode.UNKNOWN_FIELD, e.error());
    }

    // ---------------------------------------------------------------- @JsonTransparent

    @JsonTransparent
    record UserId(long value) {
    }

    @JsonTransparent
    record Tags(List<String> items) {
    }

    record Account(UserId id, Tags tags, List<UserId> friends) {
    }

    @Test
    void transparentRoundTrip() {
        assertEquals(new UserId(42), JsonConverter.fromJson("42", UserId.class));
        assertEquals("42", JsonSerializer.toJson(new UserId(42)));
        assertEquals("{\"id\":42}", JsonSerializer.toJson(Map.of("id", new UserId(42))));
    }

    @Test
    void transparentContainersInsideAggregates() {
        Account a = new Account(new UserId(42), new Tags(List.of("x", "y")),
                List.of(new UserId(1), new UserId(2)));
        String json = JsonSerializer.toJson(a);
        assertEquals("{\"id\":42,\"tags\":[\"x\",\"y\"],\"friends\":[1,2]}", json);
        Account back = JsonConverter.fromJson(json, Account.class);
        assertEquals(a, back);
    }

    record TransparentFlattenChild(int value, int extra) {
    }

    @JsonTransparent
    record TransparentWithFlatten(@JsonFlatten TransparentFlattenChild child) {
    }

    @Test
    void transparentIgnoresFlatten() {
        // A transparent type serializes as its single member's value; a @JsonFlatten on that member
        // is ignored in both directions (the member is inlined as a nested object, not spread).
        TransparentWithFlatten v = new TransparentWithFlatten(new TransparentFlattenChild(5, 6));
        String json = JsonSerializer.toJson(v);
        assertEquals("{\"value\":5,\"extra\":6}", json);
        assertEquals(v, JsonConverter.fromJson(json, TransparentWithFlatten.class));
    }

    // ---------------------------------------------------------------- @JsonFlatten

    record Page(int limit, int offset) {
    }

    record Flattened(int id, @JsonFlatten Page page) {
    }

    @Test
    void flattenInlinesMembers() {
        Flattened f = JsonConverter.fromJson("{\"id\":1,\"limit\":10,\"offset\":0}", Flattened.class);
        assertEquals(new Flattened(1, new Page(10, 0)), f);

        String json = JsonSerializer.toJson(new Flattened(1, new Page(10, 0)));
        assertEquals("{\"id\":1,\"limit\":10,\"offset\":0}", json);
    }

    // ---------------------------------------------------------------- @JsonInclude

    record Payload(
            @org.simdjson.annotation.JsonInclude(org.simdjson.annotation.JsonInclude.Include.NON_NULL)
            String nickname,
            @org.simdjson.annotation.JsonInclude(org.simdjson.annotation.JsonInclude.Include.NON_EMPTY)
            List<String> tags,
            @org.simdjson.annotation.JsonInclude(org.simdjson.annotation.JsonInclude.Include.NON_EMPTY)
            Map<String, Integer> labels,
            String always) {
    }

    @Test
    void includeNonEmptyAndNonNull() {
        assertEquals("{\"nickname\":\"n\",\"tags\":[\"a\"],\"labels\":{\"k\":1},\"always\":\"x\"}",
                JsonSerializer.toJson(new Payload("n", List.of("a"), Map.of("k", 1), "x")));
        // null nickname and empty containers are omitted; `always` is always written.
        assertEquals("{\"always\":\"x\"}",
                JsonSerializer.toJson(new Payload(null, List.of(), Map.of(), "x")));
    }

    record Range(int lo, int hi) {
    }

    record Wrapper(@JsonFlatten Page page, @JsonFlatten Range range) {
    }

    @Test
    void multipleFlattenMembers() {
        Wrapper w = JsonConverter.fromJson(
                "{\"limit\":1,\"offset\":2,\"lo\":3,\"hi\":4}", Wrapper.class);
        assertEquals(new Wrapper(new Page(1, 2), new Range(3, 4)), w);
        assertEquals("{\"limit\":1,\"offset\":2,\"lo\":3,\"hi\":4}",
                JsonSerializer.toJson(new Wrapper(new Page(1, 2), new Range(3, 4))));
    }

    /** A mutable POJO exercising naming, aliases and one-way skips. */
    @JsonNaming(CaseStyle.SNAKE_CASE)
    public static class PojoWidget {
        public String display_name;
        @JsonAlias("n")
        public int count;
        @JsonIgnore
        public String secret = "untouched";

        public PojoWidget() {
        }
    }

    @Test
    void pojoHonorsAnnotations() {
        PojoWidget w = JsonConverter.fromJson(
                "{\"display_name\":\"d\",\"n\":5,\"secret\":\"leak\"}", PojoWidget.class);
        assertEquals("d", w.display_name);
        assertEquals(5, w.count);
        assertEquals("untouched", w.secret);

        String json = JsonSerializer.toJson(w);
        assertEquals("{\"display_name\":\"d\",\"count\":5}", json);
    }

    public static class PojoOneWay {
        public String name;
        @JsonIgnore(deserialize = false)
        public String password;
        @JsonIgnore(serialize = false)
        public String computed;

        public PojoOneWay() {
        }
    }

    @Test
    void pojoHonorsIgnoreDirection() {
        // A POJO must honor the same direction semantics as a record: (deserialize = false) is still
        // deserialized, (serialize = false) is still serialized.
        PojoOneWay w = JsonConverter.fromJson(
                "{\"name\":\"n\",\"password\":\"pw\",\"computed\":\"c\"}", PojoOneWay.class);
        assertEquals("n", w.name);
        assertEquals("pw", w.password);
        assertEquals(null, w.computed);

        PojoOneWay out = new PojoOneWay();
        out.name = "n";
        out.password = "pw";
        out.computed = "c";
        String json = JsonSerializer.toJson(out);
        assertEquals("{\"name\":\"n\",\"computed\":\"c\"}", json);
    }

    // ---------------------------------------------------------------- enum annotations

    @JsonNaming(CaseStyle.SCREAMING_SNAKE_CASE)
    enum Status {
        NOT_STARTED,
        IN_PROGRESS,
        @JsonName("finished")
        @JsonAlias({"complete", "DONE"})
        DONE
    }

    record Task(Status status) {
    }

    record ByStatus(Map<Status, Integer> counts) {
    }

    @Test
    void enumMapKeysHonorAnnotations() {
        // An enum used as a map key serializes with the same JSON key as in value position, so
        // @JsonName / @JsonNaming apply to map keys too (previously the key used the Java name).
        assertEquals("{\"counts\":{\"finished\":1}}",
                JsonSerializer.toJson(new ByStatus(Map.of(Status.DONE, 1))));
        assertEquals("{\"counts\":{\"IN_PROGRESS\":2}}",
                JsonSerializer.toJson(new ByStatus(Map.of(Status.IN_PROGRESS, 2))));
        // Enum-keyed map *deserialization* is not supported (maps deserialize with String keys),
        // matching the pre-existing surface: it fails with a clear message, not silently.
        assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{\"counts\":{\"IN_PROGRESS\":2}}", ByStatus.class));
    }

    @Test
    void enumAnnotations() {
        assertEquals("{\"status\":\"NOT_STARTED\"}", JsonSerializer.toJson(new Task(Status.NOT_STARTED)));
        assertEquals("{\"status\":\"IN_PROGRESS\"}", JsonSerializer.toJson(new Task(Status.IN_PROGRESS)));
        assertEquals("{\"status\":\"finished\"}", JsonSerializer.toJson(new Task(Status.DONE)));

        assertEquals(new Task(Status.IN_PROGRESS),
                JsonConverter.fromJson("{\"status\":\"IN_PROGRESS\"}", Task.class));
        assertEquals(new Task(Status.DONE), JsonConverter.fromJson("{\"status\":\"finished\"}", Task.class));
        assertEquals(new Task(Status.DONE), JsonConverter.fromJson("{\"status\":\"complete\"}", Task.class));
        assertEquals(new Task(Status.DONE), JsonConverter.fromJson("{\"status\":\"DONE\"}", Task.class));
        // The Java constant name is not accepted once rename_all applies.
        assertThrows(SimdjsonError.class,
                () -> JsonConverter.fromJson("{\"status\":\"inProgress\"}", Task.class));
    }

    // ---------------------------------------------------------------- long / escaped keys

    record LongKeys(
            @JsonName("a_very_long_key_name_that_exceeds_the_key_selector_limit_of_63_chars") int value,
            @JsonAlias("alt") int other) {
    }

    @Test
    void longKeysFallback() {
        LongKeys k = JsonConverter.fromJson(
                "{\"alt\":2,\"a_very_long_key_name_that_exceeds_the_key_selector_limit_of_63_chars\":1}",
                LongKeys.class);
        assertEquals(1, k.value());
        assertEquals(2, k.other());
    }

    record EscapedKeys(
            @JsonName("say \"hi\"") int quoted,
            @JsonName("back\\slash") int backslash,
            @JsonName("tab\there") int tab) {
    }

    @Test
    void escapedKeys() {
        String json = JsonSerializer.toJson(new EscapedKeys(1, 2, 3));
        assertEquals("{\"say \\\"hi\\\"\":1,\"back\\\\slash\":2,\"tab\\there\":3}", json);
        EscapedKeys e = JsonConverter.fromJson(json, EscapedKeys.class);
        assertEquals(1, e.quoted());
        assertEquals(2, e.backslash());
        assertEquals(3, e.tab());
    }

    @Test
    void duplicateKeyFollowsLastOccurrence() {
        // The Java port keeps the project's single-pass walk semantics: a repeated key overwrites
        // the earlier value (the C++ reflected path documents first-wins instead).
        EscapedKeys e = JsonConverter.fromJson(
                "{\"say \\\"hi\\\"\":4,\"back\\\\slash\":5,\"tab\\u0009here\":6,\"say \\\"hi\\\"\":7}",
                EscapedKeys.class);
        assertEquals(7, e.quoted());
        assertEquals(6, e.tab());
    }

    @JsonDenyUnknownFields
    record StrictFlatten(int id, @JsonFlatten Page page) {
    }

    @Test
    void flattenWithDenyUnknownFields() {
        StrictFlatten f = JsonConverter.fromJson("{\"offset\":2,\"id\":1,\"limit\":3}", StrictFlatten.class);
        assertEquals(new StrictFlatten(1, new Page(3, 2)), f);
        // The flattened structure must not appear as a nested object.
        SimdjsonError e = assertThrows(SimdjsonError.class, () -> JsonConverter.fromJson(
                "{\"offset\":2,\"id\":1,\"limit\":3,\"page\":{}}", StrictFlatten.class));
        assertEquals(ErrorCode.UNKNOWN_FIELD, e.error());
    }

    @Test
    void flattenMissingRequiredMemberIsError() {
        SimdjsonError e = assertThrows(SimdjsonError.class,
                () -> JsonConverter.fromJson("{\"id\":1,\"limit\":3}", Flattened.class));
        assertEquals(ErrorCode.NO_SUCH_FIELD, e.error());
    }

    @Test
    void flattenDoesNotAcceptNestedObject() {
        SimdjsonError e = assertThrows(SimdjsonError.class, () -> JsonConverter.fromJson(
                "{\"id\":1,\"page\":{\"limit\":1,\"offset\":2}}", Flattened.class));
        assertEquals(ErrorCode.NO_SUCH_FIELD, e.error());
    }

    @JsonDenyUnknownFields
    record StrictSkipped(String name, @JsonIgnore int secret) {
    }

    @Test
    void denyUnknownTreatsSkippedKeyAsUnknown() {
        assertEquals(new StrictSkipped("a", 0),
                JsonConverter.fromJson("{\"name\":\"a\"}", StrictSkipped.class));
        SimdjsonError e = assertThrows(SimdjsonError.class,
                () -> JsonConverter.fromJson("{\"name\":\"a\",\"secret\":1}", StrictSkipped.class));
        assertEquals(ErrorCode.UNKNOWN_FIELD, e.error());
    }

    @Test
    void denyUnknownComparesEscapedKeysAfterUnescaping() {
        Strict s = JsonConverter.fromJson("{\"n\\u0061me\":\"c\",\"age\":4}", Strict.class);
        assertEquals(new Strict("c", 4), s);
    }

    // ---------------------------------------------------------------- JSON null mapping

    record Nullable(Optional<String> name, Optional<Integer> count,
            Optional<List<String>> tags, Optional<String> note) {
    }

    @Test
    void jsonNullMapsToOptionalEmpty() {
        // Real-world documents contain JSON null in optional fields; Optional absorbs it.
        Nullable n = JsonConverter.fromJson(
                "{\"name\":null,\"count\":null,\"tags\":null,\"note\":null}", Nullable.class);
        assertEquals(Optional.empty(), n.name());
        assertEquals(Optional.empty(), n.count());
        assertEquals(Optional.empty(), n.tags());
        assertEquals(Optional.empty(), n.note());
    }

    // ---------------------------------------------------------------- DOM-sourced conversion

    @Test
    void annotationsApplyToDomSourcedConversion() {
        // The same reflected plan backs fromDom, so the annotations apply there too.
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomElement root = parser.parse(
                    "{\"display_name\":\"d\",\"n\":5}");
            PojoWidget w = JsonConverter.fromDom(root, PojoWidget.class);
            assertEquals("d", w.display_name);
            assertEquals(5, w.count);
        }
    }

    @JsonNaming(CaseStyle.CAMEL_CASE)
    record RequestMeta(String request_id, @JsonDefaultValue int retry_count) {
    }

    record Trace(@JsonFlatten RequestMeta meta, @JsonAlias("span") String span_id) {
    }

    record UserPage(long id, @JsonFlatten Page page, @JsonFlatten Trace trace) {
    }

    @Test
    void flattenNestedParityWithCppUserPage() {
        // Mirrors tests/builder/static_reflection_annotations_tests.cpp flatten_deserialize_test:
        // any order, the flattened members' defaults and aliases apply.
        UserPage p = JsonConverter.fromJson(
                "{\"span\":\"s2\",\"offset\":5,\"requestId\":\"r2\",\"id\":3,\"limit\":4}",
                UserPage.class);
        assertEquals(3, p.id());
        assertEquals(4, p.page().limit());
        assertEquals(5, p.page().offset());
        assertEquals(0, p.trace().meta().retry_count());
        assertEquals("s2", p.trace().span_id());

        // A missing required member of a flattened structure is an error.
        assertEquals(ErrorCode.NO_SUCH_FIELD,
                assertThrows(SimdjsonError.class, () -> JsonConverter.fromJson(
                        "{\"id\":3,\"offset\":5,\"requestId\":\"r\",\"span_id\":\"s\"}",
                        UserPage.class)).error());
    }

    // ---------------------------------------------------------------- scan fallback with mixed keys

    record MixedKeys(
            @JsonName("a_very_long_key_name_that_exceeds_the_key_selector_limit_of_63_characters_x") int big,
            @JsonName("say \"hi\"") int quoted,
            @JsonAlias("alt") int other,
            int plain) {
    }

    @Test
    void scanFallbackMixesLongEscapedAliasAndPlainKeys() {
        MixedKeys m = JsonConverter.fromJson(
                "{\"plain\":9,\"alt\":2,\"say \\\"hi\\\"\":5,"
                        + "\"a_very_long_key_name_that_exceeds_the_key_selector_limit_of_63_characters_x\":1}",
                MixedKeys.class);
        assertEquals(1, m.big());
        assertEquals(5, m.quoted());
        assertEquals(2, m.other());
        assertEquals(9, m.plain());
        assertEquals("{\"a_very_long_key_name_that_exceeds_the_key_selector_limit_of_63_characters_x\":1,"
                + "\"say \\\"hi\\\"\":5,\"other\":2,\"plain\":9}", JsonSerializer.toJson(m));
    }

    // ---------------------------------------------------------------- combined annotations

    record Combined(@JsonName("n") @JsonAlias("num") @JsonDefaultValue int count) {
    }

    @Test
    void nameAliasAndDefaultCombined() {
        assertEquals(new Combined(5), JsonConverter.fromJson("{\"n\":5}", Combined.class));
        assertEquals(new Combined(5), JsonConverter.fromJson("{\"num\":5}", Combined.class));
        // @JsonDefaultValue: a missing key (under every name) is not an error.
        assertEquals(new Combined(0), JsonConverter.fromJson("{}", Combined.class));
    }

    // ---------------------------------------------------------------- misconfiguration

    @JsonTransparent
    record TwoMembers(int a, int b) {
    }

    @JsonTransparent
    record NoMembers() {
    }

    @Test
    void transparentRequiresExactlyOneMember() {
        IllegalArgumentException e1 = assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{\"a\":1,\"b\":2}", TwoMembers.class));
        assertTrue(e1.getMessage().contains("exactly one"), e1.getMessage());
        assertThrows(IllegalArgumentException.class, () -> JsonConverter.fromJson("{}", NoMembers.class));
        // The serializer enforces the same invariant.
        assertThrows(IllegalArgumentException.class,
                () -> JsonSerializer.toJson(new TwoMembers(1, 2)));
    }

    /** A POJO flatten child (mutable, not a record): exercises the instance pre-creation path. */
    public static class PojoInner {
        public int a;
        public int b;

        public PojoInner() {
        }
    }

    public static class PojoOuter {
        public int id;
        @JsonFlatten
        public PojoInner inner;

        public PojoOuter() {
        }
    }

    @Test
    void flattenMemberOfPojoType() {
        PojoOuter o = JsonConverter.fromJson("{\"id\":1,\"a\":2,\"b\":3}", PojoOuter.class);
        assertEquals(1, o.id);
        assertEquals(2, o.inner.a);
        assertEquals(3, o.inner.b);
        // A POJO flatten child inside a record parent.
        record RecOuter(int id, @JsonFlatten PojoInner pin) {
        }
        RecOuter r = JsonConverter.fromJson("{\"id\":1,\"a\":2,\"b\":3}", RecOuter.class);
        assertEquals(2, r.pin().a);
        assertEquals(3, r.pin().b);
    }

    record EscapedChild(@JsonName("say \"hi\"") int q, int n) {
    }

    record EscapedParent(@JsonFlatten EscapedChild c, int id) {
    }

    @Test
    void escapedKeyInsideFlattenedChild() {
        // The key must be unescaped exactly once (unescapedKey() consumes it); re-reading it while
        // recursing into the flatten child used to NPE.
        EscapedParent p = JsonConverter.fromJson("{\"say \\\"hi\\\"\":5,\"n\":6,\"id\":1}",
                EscapedParent.class);
        assertEquals(5, p.c().q());
        assertEquals(6, p.c().n());
        assertEquals(1, p.id());
    }

    record FlattenTransparent(@JsonFlatten UserId id, int x) {
    }

    @Test
    void flattenOfTransparentTypeIsRejected() {
        // A transparent type has no member keys to inline, so flattening it is ambiguous and must
        // be rejected in both directions rather than silently disagreeing.
        assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{\"id\":1,\"x\":2}", FlattenTransparent.class));
        assertThrows(IllegalArgumentException.class,
                () -> JsonSerializer.toJson(new FlattenTransparent(new UserId(1), 2)));
    }

    @JsonDenyUnknownFields
    record StrictFlatChild(int a, int b) {
    }

    record LooseParentOfStrict(int id, @JsonFlatten StrictFlatChild c) {
    }

    @Test
    void strictFlattenChildPropagatesDenyUnknownFields() {
        // A strict type merged into a loose parent must still reject unknown keys for the merged
        // aggregate; otherwise its @JsonDenyUnknownFields would be silently lost.
        assertEquals(new LooseParentOfStrict(1, new StrictFlatChild(2, 3)),
                JsonConverter.fromJson("{\"id\":1,\"a\":2,\"b\":3}", LooseParentOfStrict.class));
        assertEquals(ErrorCode.UNKNOWN_FIELD,
                assertThrows(SimdjsonError.class, () -> JsonConverter.fromJson(
                        "{\"id\":1,\"a\":2,\"b\":3,\"x\":9}", LooseParentOfStrict.class)).error());
    }

    record FlatIgnored(int x, @JsonFlatten @JsonIgnore Inner inner) {
    }

    record Inner(int y) {
    }

    @Test
    void ignoredFlattenMemberIsLeftNull() {
        FlatIgnored f = JsonConverter.fromJson("{\"x\":1,\"y\":9}", FlatIgnored.class);
        assertEquals(1, f.x());
        assertEquals(null, f.inner());
    }

    @Test
    void typeMismatchIsIncorrectType() {
        assertEquals(ErrorCode.INCORRECT_TYPE,
                assertThrows(SimdjsonError.class,
                        () -> JsonConverter.fromJson("{\"name\":123}", Strict.class)).error());
    }

    // ---------------------------------------------------------------- inheritance and concurrency

    @JsonNaming(CaseStyle.SNAKE_CASE)
    public static class Base {
        public String base_name;

        public Base() {
        }
    }

    @JsonNaming(CaseStyle.SNAKE_CASE)
    public static class Derived extends Base {
        public int derived_count;

        public Derived() {
        }
    }

    @Test
    void pojoInheritedFieldsAreBound() {
        Derived d = JsonConverter.fromJson("{\"base_name\":\"b\",\"derived_count\":3}", Derived.class);
        assertEquals("b", d.base_name);
        assertEquals(3, d.derived_count);
    }

    @Test
    void planCachesAreSafeUnderConcurrency() throws Exception {
        java.util.concurrent.ExecutorService ex =
                java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<Boolean>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 200; i++) {
                final int n = i;
                futures.add(ex.submit(() -> {
                    Page p = JsonConverter.fromJson("{\"limit\":" + n + ",\"offset\":1}", Page.class);
                    Page back = JsonConverter.fromJson(JsonSerializer.toJson(p), Page.class);
                    return p.equals(back) && back.limit() == n;
                }));
            }
            for (java.util.concurrent.Future<Boolean> f : futures) {
                assertTrue(f.get());
            }
        } finally {
            ex.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- empty key (scan fallback)

    record EmptyKey(@JsonName("") int v, int other) {
    }

    @Test
    void emptyJsonNameUsesScanFallback() {
        // A KeySelector cannot hold an empty key, so this routes through the scan path.
        EmptyKey e = JsonConverter.fromJson("{\"\":5,\"other\":1}", EmptyKey.class);
        assertEquals(5, e.v());
        assertEquals(1, e.other());
        assertEquals("{\"\":5,\"other\":1}", JsonSerializer.toJson(e));
    }

    // ---------------------------------------------------------------- key collision

    record AliasCollision(@JsonAlias("b") int a, String b) {
    }

    record SelectorCollision(@JsonName("say \"hi\"") int x, @JsonAlias("say \"hi\"") int y) {
    }

    @Test
    void collidingJsonKeysAreRejectedAtPlanBuild() {
        IllegalArgumentException e1 = assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{\"a\":1,\"b\":\"s\"}", AliasCollision.class));
        assertTrue(e1.getMessage().contains("Duplicate JSON key"), e1.getMessage());
        // The same check applies on the scan path (escaped keys cannot enter a KeySelector).
        IllegalArgumentException e2 = assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{\"x\":1}", SelectorCollision.class));
        assertTrue(e2.getMessage().contains("Duplicate JSON key"), e2.getMessage());
    }

    record CollisionChild(int x, int y) {
    }

    record SerializerCollision(int x, @JsonFlatten CollisionChild child) {
    }

    @Test
    void serializerRejectsFlattenKeyCollision() {
        // A member key that a flattened member also emits must be rejected at plan-build time, not
        // silently serialized as a duplicate JSON key.
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> JsonSerializer.toJson(new SerializerCollision(1, new CollisionChild(9, 2))));
        assertTrue(e.getMessage().contains("Duplicate JSON key"), e.getMessage());
        // The deserializer rejects the same shape.
        assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{\"x\":1,\"y\":2}", SerializerCollision.class));
    }

    public static class MutuallyFlatA {
        @JsonFlatten
        public MutuallyFlatB b;
        public int x;

        public MutuallyFlatA() {
        }
    }

    public static class MutuallyFlatB {
        @JsonFlatten
        public MutuallyFlatA a;
        public int y;

        public MutuallyFlatB() {
        }
    }

    @Test
    void mutualFlattenDoesNotRecurseAtPlanBuild() {
        // Serializing a mutual flatten graph must terminate with the write-time depth guard, not a
        // StackOverflowError from building the collision-check plan recursively.
        MutuallyFlatA a = new MutuallyFlatA();
        a.x = 1;
        MutuallyFlatB b = new MutuallyFlatB();
        b.y = 2;
        a.b = b;
        b.a = a;
        assertThrows(SimdjsonError.class, () -> JsonSerializer.toJson(a));
    }

    record Diamond(int k) {
    }

    record DiamondLeft(@JsonFlatten Diamond d) {
    }

    record DiamondRight(@JsonFlatten Diamond d) {
    }

    record DiamondTop(@JsonFlatten DiamondLeft left, @JsonFlatten DiamondRight right) {
    }

    @Test
    void diamondFlattenIsRejected() {
        // Two flattened members that both flatten the same type introduce the same key twice; both
        // directions must reject it (the deserializer's flatten walk is path-based, not global).
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> JsonConverter.fromJson("{\"k\":1}", DiamondTop.class));
        assertTrue(e.getMessage().contains("Duplicate JSON key"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> JsonSerializer.toJson(new DiamondTop(new DiamondLeft(new Diamond(1)),
                        new DiamondRight(new Diamond(2)))));
    }

    // ---------------------------------------------------------------- numeric bounds

    record Nums(int i, long l, double d, byte b, short s, Integer bi, Long bl) {
    }

    @Test
    void numericExtremes() {
        Nums n = JsonConverter.fromJson(
                "{\"i\":2147483647,\"l\":-9223372036854775808,\"d\":-1.7976931348623157e308,"
                        + "\"b\":-128,\"s\":32767,\"bi\":-2147483648,\"bl\":9223372036854775807}",
                Nums.class);
        assertEquals(Integer.MAX_VALUE, n.i());
        assertEquals(Long.MIN_VALUE, n.l());
        assertEquals(-Double.MAX_VALUE, n.d());
        assertEquals(Byte.MIN_VALUE, n.b());
        assertEquals(Short.MAX_VALUE, n.s());
        assertEquals(Integer.MIN_VALUE, n.bi());
        assertEquals(Long.MAX_VALUE, n.bl());
    }

    // ---------------------------------------------------------------- corner cases

    record IncludePrimitives(
            @org.simdjson.annotation.JsonInclude(
                    org.simdjson.annotation.JsonInclude.Include.NON_EMPTY) int n,
            @org.simdjson.annotation.JsonInclude(
                    org.simdjson.annotation.JsonInclude.Include.NON_NULL) boolean b) {
    }

    @Test
    void includePolicyNeverDropsPrimitives() {
        // A primitive has no null/empty state, so 0/false are always written.
        assertEquals("{\"n\":0,\"b\":false}", JsonSerializer.toJson(new IncludePrimitives(0, false)));
    }

    record IgnorePlusName(@JsonIgnore @JsonName("x") String secret, int keep) {
    }

    @Test
    void ignoreWinsOverName() {
        IgnorePlusName v = JsonConverter.fromJson("{\"x\":\"s\",\"keep\":1}", IgnorePlusName.class);
        assertEquals(null, v.secret());
        assertEquals(1, v.keep());
        assertEquals("{\"keep\":1}", JsonSerializer.toJson(new IgnorePlusName("s", 1)));
    }

    @JsonNaming(CaseStyle.SNAKE_CASE)
    record AlreadySnake(String snake_case, int camelCase) {
    }

    @Test
    void namingIsAppliedRegardlessOfSourceCasing() {
        assertEquals("{\"snake_case\":\"a\",\"camel_case\":1}",
                JsonSerializer.toJson(new AlreadySnake("a", 1)));
        assertEquals(new AlreadySnake("a", 1),
                JsonConverter.fromJson("{\"snake_case\":\"a\",\"camel_case\":1}", AlreadySnake.class));
    }

    // ---------------------------------------------------------------- nested records + enums

    enum Color {
        RED, GREEN
    }

    record Nested(String name, Page page, Optional<Color> color) {
    }

    @Test
    void nestedRecordsAndEnums() {
        Nested n = JsonConverter.fromJson(
                "{\"name\":\"x\",\"page\":{\"limit\":1,\"offset\":2},\"color\":\"RED\"}", Nested.class);
        assertEquals(new Nested("x", new Page(1, 2), Optional.of(Color.RED)), n);
    }
}