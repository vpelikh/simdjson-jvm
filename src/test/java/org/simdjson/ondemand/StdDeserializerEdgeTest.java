package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Edge cases and failure modes of the generic on-demand deserializer (issue #10 completion):
 * empty/missing/null members, duplicate keys, numeric overflow, error propagation through
 * containers, forEach aborts, and malformed JSON surfacing through deserialization.
 */
class StdDeserializerEdgeTest {

    record Box(int value) {
    }

    record Config(Optional<Integer> timeout, Optional<String> host, int required) {
    }

    record Nested(Box inner, List<Box> boxes, Map<String, Box> byName) {
    }

    enum Mode {
        ON, OFF
    }

    // ------------------------------------------------------------------ null / missing

    @Test
    void nullValueToOptionalBecomesEmpty() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"timeout\":null,\"host\":\"h\",\"required\":1}";
            Config c = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Config.class));
            assertEquals(Optional.empty(), c.timeout());
            assertEquals(Optional.of("h"), c.host());
        }
    }

    @Test
    void missingOptionalMemberIsEmpty() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"required\":5}";
            Config c = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Config.class));
            assertEquals(Optional.empty(), c.timeout());
            assertEquals(Optional.empty(), c.host());
            assertEquals(5, c.required());
        }
    }

    @Test
    void missingRequiredMemberIsNoSuchField() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"timeout\":1,\"host\":\"h\"}"; // missing `required`
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> parser.iterate(json)
                            .deserialize(StdDeserializer.forClass(Config.class))).error());
        }
    }

    @Test
    void scalarNullToBuiltInIsIncorrectType() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("null")
                            .deserialize(StdDeserializer.forInteger())).error());
        }
    }

    // ------------------------------------------------------------------ numeric edge cases

    @Test
    void intOverflowIsNumberOutOfRange() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Fits in long but not int.
            assertEquals(ErrorCode.NUMBER_OUT_OF_RANGE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("3000000000")
                            .deserialize(StdDeserializer.forInteger())).error());
        }
    }

    @Test
    void uint64BoundaryFromValue() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // 18446744073709551615 (uint64 max) as a raw long bit pattern is -1.
            OnDemandDocument doc = parser.iterate("{\"v\":18446744073709551615}");
            assertEquals(-1L, doc.atKey("v").getUint64());
        }
    }

    @Test
    void numericStringInsideRecord() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // An int member that is a JSON string is an incorrect type.
            String json = "{\"value\":\"not-a-number\"}";
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate(json)
                            .deserialize(StdDeserializer.forClass(Box.class))).error());
        }
    }

    // ------------------------------------------------------------------ type mismatches / duplicate keys

    @Test
    void typeMismatchInNestedRecordPropagates() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // inner.value should be an int but is a string.
            String json = "{\"inner\":{\"value\":\"x\"},\"boxes\":[],\"byName\":{}}";
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate(json)
                            .deserialize(StdDeserializer.forClass(Nested.class))).error());
        }
    }

    @Test
    void typeMismatchInsideListPropagates() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"inner\":{\"value\":1},\"boxes\":[{\"value\":2},{\"value\":\"oops\"}],"
                    + "\"byName\":{}}";
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate(json)
                            .deserialize(StdDeserializer.forClass(Nested.class))).error());
        }
    }

    @Test
    void typeMismatchInsideMapValuePropagates() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"inner\":{\"value\":1},\"boxes\":[],"
                    + "\"byName\":{\"a\":{\"value\":\"bad\"}}}";
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate(json)
                            .deserialize(StdDeserializer.forClass(Nested.class))).error());
        }
    }

    @Test
    void duplicateKeyUsesPhysicalLastValue() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // The physical last occurrence of `value` wins in a single-pass walk of a Box object.
            String json = "{\"value\":1,\"value\":2}";
            Box b = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Box.class));
            assertEquals(2, b.value());
        }
    }

    // ------------------------------------------------------------------ forEach abort

    @Test
    void forEachAbortsOnErrorCode() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":1,\"b\":2,\"c\":3}");
            KeySelector sel = KeySelector.of("a", "c");
            final int[] visited = new int[1];
            ErrorCode e = doc.getObject().forEach(sel, (index, value) -> {
                visited[0]++;
                return ErrorCode.UNEXPECTED_ERROR; // abort on first match
            });
            assertEquals(ErrorCode.UNEXPECTED_ERROR, e);
            assertEquals(1, visited[0]);
        }
    }

    @Test
    void forEachSkipsNonMatchedKeys() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":1,\"zzz\":9,\"b\":2,\"ignored\":8,\"c\":3}");
            KeySelector sel = KeySelector.of("a", "b", "c");
            List<Integer> matched = new java.util.ArrayList<>();
            ErrorCode e = doc.getObject().forEach(sel, (index, value) -> {
                matched.add(value.getInt32());
                return ErrorCode.SUCCESS;
            });
            assertEquals(ErrorCode.SUCCESS, e);
            assertEquals(List.of(1, 2, 3), matched);
        }
    }

    // ------------------------------------------------------------------ collections of edge values

    @Test
    void listElementTypeMismatchAbortsWholeResult() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("[1,2,\"three\"]")
                            .deserialize(StdDeserializer.forList(StdDeserializer.forInteger()))).error());
        }
    }

    @Test
    void listHonorsOptionalElements() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "[1,null,3]";
            List<Optional<Integer>> got = parser.iterate(json)
                    .deserialize(StdDeserializer.forList(
                            StdDeserializer.forOptional(StdDeserializer.forInteger())));
            assertEquals(List.of(Optional.of(1), Optional.empty(), Optional.of(3)), got);
        }
    }

    // ------------------------------------------------------------------ malformed / invalid input

    @Test
    void objectWhereScalarExpectedIsIncorrectType() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("{\"a\":1}")
                            .deserialize(StdDeserializer.forInteger())).error());
        }
    }

    @Test
    void arrayWhereRecordExpectedIsIncorrectType() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("[1,2]")
                            .deserialize(StdDeserializer.forClass(Box.class))).error());
        }
    }

    @Test
    void emptyObjectMcansMissingMembers() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Empty object fails because required members are absent.
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("{}")
                            .deserialize(StdDeserializer.forClass(Box.class))).error());
        }
    }

    @Test
    void enumUsesStringNameCaseSensitively() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(Mode.ON, parser.iterate("\"ON\"")
                    .deserialize(StdDeserializer.forEnum(Mode.class)));
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("\"on\"")
                            .deserialize(StdDeserializer.forEnum(Mode.class))).error());
        }
    }

    // ------------------------------------------------------------------ cross-package packaging sanity

    @Test
    void deserializerInheritsDocumentIteration() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"inner\":{\"value\":7},\"boxes\":[],\"byName\":{}}");
            Nested n = doc.deserialize(StdDeserializer.forClass(Nested.class));
            assertEquals(7, n.inner().value());
            assertTrue(n.boxes().isEmpty());
            assertTrue(n.byName().isEmpty());
        }
    }

    // ------------------------------------------------------------------ POJO field edge cases

    /** A base class with a plain field (exercises the superclass walk in the POJO plan). */
    public static class PojoBase {
        public int a;
    }

    /** A subclass adding a field; both must be deserialized. */
    public static class PojoDerived extends PojoBase {
        public int b;
    }

    /** A POJO whose fields are private; the setter must still reach them. */
    public static class PojoPrivate {
        private int x;
        private int y;

        public int sum() {
            return x + y;
        }
    }

    @Test
    void pojoDeserializesInheritedFields() {
        try (OnDemandParser parser = new OnDemandParser()) {
            PojoDerived d = parser.iterate("{\"a\":1,\"b\":2}")
                    .deserialize(StdDeserializer.forClass(PojoDerived.class));
            assertEquals(1, d.a);
            assertEquals(2, d.b);
        }
    }

    @Test
    void pojoDeserializesPrivateFields() {
        try (OnDemandParser parser = new OnDemandParser()) {
            PojoPrivate p = parser.iterate("{\"x\":3,\"y\":4}")
                    .deserialize(StdDeserializer.forClass(PojoPrivate.class));
            assertEquals(7, p.sum());
        }
    }

    @Test
    void pojoSkipsUnknownFields() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // A JSON key unknown to the POJO is ignored, not an error.
            PojoPrivate p = parser.iterate("{\"x\":5,\"unknown\":99,\"y\":6}")
                    .deserialize(StdDeserializer.forClass(PojoPrivate.class));
            assertEquals(11, p.sum());
        }
    }

    @Test
    void recordListMemberEmptyArrayYieldsEmptyList() {
        try (OnDemandParser parser = new OnDemandParser()) {
            Nested n = parser.iterate("{\"inner\":{\"value\":7},\"boxes\":[],\"byName\":{}}")
                    .deserialize(StdDeserializer.forClass(Nested.class));
            assertTrue(n.boxes().isEmpty());
        }
    }

    @Test
    void nullForNonOptionalListMemberIsIncorrectType() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // A JSON null where a required List is expected is a type error, not NO_SUCH_FIELD.
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("{\"inner\":{\"value\":1},\"boxes\":null,\"byName\":{}}")
                            .deserialize(StdDeserializer.forClass(Nested.class))).error());
        }
    }

    // ------------------------------------------------------------------ escaped-key matching

    /** A record whose component name matches an escaped JSON key ({"a\\u0041b"} -> "aAb"). */
    record EscapedKey(int aAb) {
    }

    @Test
    void escapedJsonKeyMatchesViaUnescapeFallback() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // The JSON key contains \u0041 (capital 'A'); the selector key is "aAb".
            EscapedKey e = parser.iterate("{\"a\\u0041b\":7}")
                    .deserialize(StdDeserializer.forClass(EscapedKey.class));
            assertEquals(7, e.aAb());
        }
    }

    @Test
    void forEachMatchesEscapedKeyViaUnescapeFallback() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\\u0041b\":7}");
            KeySelector sel = KeySelector.of("aAb");
            final int[] got = new int[1];
            ErrorCode e = doc.getObject().forEach(sel, (index, value) -> {
                got[0] = value.getInt32();
                return ErrorCode.SUCCESS;
            });
            assertEquals(ErrorCode.SUCCESS, e);
            assertEquals(7, got[0]);
        }
    }

    /** A record whose components are matched by a mix of escaped and raw JSON keys. */
    record Profile(String name, int age, String note) {
    }

    @Test
    void escapedAndRawKeysInterleaveInOneObject() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // "n\u0061me" unescapes to "name"; "age" and "note" are raw keys. The escaped key
            // comes first so the unescape fallback must not disturb iteration of the raw keys.
            String json = "{\"n\\u0061me\":\"Alice\",\"age\":30,\"note\":\"hi\"}";
            Profile p = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Profile.class));
            assertEquals("Alice", p.name());
            assertEquals(30, p.age());
            assertEquals("hi", p.note());
        }
    }

    @Test
    void escapedKeyMixedAndRawKeysReordered() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Escaped key appears in the middle, after a raw key, to check continuation both ways.
            String json = "{\"age\":30,\"n\\u0061me\":\"Bob\",\"note\":\"x\"}";
            Profile p = parser.iterate(json)
                    .deserialize(StdDeserializer.forClass(Profile.class));
            assertEquals("Bob", p.name());
            assertEquals(30, p.age());
            assertEquals("x", p.note());
        }
    }

    @Test
    void forEachSkipsUnmatchedEscapedKeyAmongMatched() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // "age" is raw, "tot\u0061l" is an escaped matched key, "zz\u007a" (-> "zzz") is an
            // escaped key not in the selector and must be skipped without disturbing iteration.
            OnDemandDocument doc = parser.iterate(
                    "{\"age\":30,\"tot\\u0061l\":1,\"zz\\u007a\":5}");
            KeySelector sel = KeySelector.of("age", "total");
            java.util.Map<String, Integer> got = new java.util.LinkedHashMap<>();
            ErrorCode e = doc.getObject().forEach(sel, (index, value) -> {
                got.put(sel.key(index), value.getInt32());
                return ErrorCode.SUCCESS;
            });
            assertEquals(ErrorCode.SUCCESS, e);
            assertEquals(2, got.size());
            assertEquals(30, got.get("age"));
            assertEquals(1, got.get("total"));
        }
    }
}