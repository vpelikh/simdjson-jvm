package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.dom.ElementType;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the on-demand API (issue #10): {@link OnDemandParser}, {@link OnDemandDocument},
 * {@link OnDemandValue}, {@link OnDemandArray}, {@link OnDemandObject}, {@link OnDemandField}
 * and {@link OnDemandNumber} end to end through the real two-stage parser.
 */
class OnDemandParserTest {

    private static final String DOC =
            "{\"a\":[1,2,{\"b\":true}],\"c\":\"hello\",\"d\":3.5,\"e\":null,\"f\":-42,\"g\":false}";

    // ------------------------------------------------------------------ basics

    @Test
    void parsesObjectRoot() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(DOC);
            assertEquals(JsonType.OBJECT, doc.type());
            doc.getObject();
        }
    }

    @Test
    void parsesArrayRoot() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[1,2,3]");
            assertEquals(JsonType.ARRAY, doc.type());
            doc.getArray();
        }
    }

    @Test
    void unclosedRootContainerReportsIncomplete() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // An unclosed root array: document::get_array() must cleanly report
            // INCOMPLETE_ARRAY_OR_OBJECT (via start_root_array/check_root_array),
            // not succeed silently.
            OnDemandDocument arr = parser.iterate("[1,2");
            assertEquals(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT,
                    assertThrows(SimdjsonError.class, arr::getArray).error());

            OnDemandDocument obj = parser.iterate("{\"a\":1");
            assertEquals(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT,
                    assertThrows(SimdjsonError.class, obj::getObject).error());
        }
    }

    @Test
    void wrongRootTypeReportsIncorrectType() {
        // Upstream gates the root token before the end-of-document sentinel check
        // (value_iterator::start_root_object / start_root_array both call start_container first),
        // so asking for the other container kind is a type error, not a truncation error: an
        // array-rooted document must not be reported as INCOMPLETE_ARRAY_OR_OBJECT just because
        // its last structural token is `]` rather than `}`.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument arr = parser.iterate("[{\"a\":1},{\"b\":2}]");
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, arr::getObject).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, arr::countFields).error());

            OnDemandDocument obj = parser.iterate("{\"a\":1}");
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, obj::getArray).error());
        }
    }

    @Test
    void skipChildIncompleteContainer() {
        // Mirrors upstream ondemand_error_tests.skip_child_incomplete_container: walking a whole
        // unclosed container via json_iterator::skip_child must report INCOMPLETE_ARRAY_OR_OBJECT,
        // not TAPE_ERROR, including when the walk reads to the end of the tape/batch. Closed
        // containers still succeed.
        try (OnDemandParser parser = new OnDemandParser()) {
            String[] incomplete = {"[", "{", "[[0]", "{\"a\":{}"};
            for (String json : incomplete) {
                OnDemandDocument doc = parser.iterate(json);
                assertEquals(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT,
                        assertThrows(SimdjsonError.class, doc::rawJson).error(), json);
            }
            String[] closed = {"[]", "{}", "[[0]]", "{\"a\":{}}"};
            for (String json : closed) {
                OnDemandDocument doc = parser.iterate(json);
                assertEquals(json, doc.rawJson(), json);
            }
        }
    }

    @Test
    void invalidJsonReportsError() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // On-demand is lazy: iterate() runs only stage 1, so clearly-invalid JSON that
            // stage 1 still can tokenize may pass iterate and fail on access instead.
            OnDemandDocument doc;
            try {
                doc = parser.iterate("{not json}");
            } catch (SimdjsonError e) {
                // stage 1 may reject it outright
                return;
            }
            // Otherwise the error surfaces when consuming the object: either iterate() threw
            // for a badly malformed input, or iteration raised while enumerating fields.
            boolean errored = false;
            try {
                for (OnDemandField f : doc.getObject()) {
                    f.unescapedKey();
                }
            } catch (RuntimeException ex) {
                errored = true;
            }
            assertTrue(errored,
                    "malformed JSON was consumed cleanly (no error surfaced) while iterating object");
        }
    }

    @Test
    void malformedObjectIterationDoesNotLeakSimdjsonError() {
        // A malformed (structural) object that stage 1 may still tokenize. If it is accepted,
        // iteration must surface the corruption gracefully (terminate or throw
        // NoSuchElementException), never leak a raw SimdjsonError from hasNext()/next().
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc;
            try {
                doc = parser.iterate("{\"a\":1 \"b\":2}");
            } catch (SimdjsonError e) {
                return; // stage 1 rejected it outright; nothing to iterate
            }
            OnDemandObject obj = doc.getObject();
            try {
                for (OnDemandField f : obj) {
                    f.unescapedKey();
                }
            } catch (SimdjsonError ex) {
                throw new AssertionError("iterator leaked SimdjsonError: " + ex.error(), ex);
            } catch (NoSuchElementException expected) {
                // Graceful termination is acceptable.
            }
        }
    }

    @Test
    void malformedArrayIterationDoesNotLeakSimdjsonError() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc;
            try {
                doc = parser.iterate("[1 2 3]");
            } catch (SimdjsonError e) {
                return; // stage 1 rejected it outright; nothing to iterate
            }
            OnDemandArray arr = doc.getArray();
            try {
                for (OnDemandValue ignored : arr) {
                    // no-op
                }
            } catch (SimdjsonError ex) {
                throw new AssertionError("iterator leaked SimdjsonError: " + ex.error(), ex);
            } catch (NoSuchElementException expected) {
                // Graceful termination is acceptable.
            }
        }
    }

    // ------------------------------------------------------------------ scalars

    @Test
    void documentScalarValues() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(42L, parser.iterate("42").getInt64());
            assertEquals(-42L, parser.iterate("-42").getInt64());
            assertEquals(3.5, parser.iterate("3.5").getDouble(), 1e-12);
            assertEquals("hi", parser.iterate("\"hi\"").getString());
            assertEquals(true, parser.iterate("true").getBool());
            assertEquals(false, parser.iterate("false").getBool());
            assertTrue(parser.iterate("null").isNull());
        }
    }

    @Test
    void valueScalars() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(DOC);
            OnDemandValue a = doc.atKey("a");
            OnDemandValue c = doc.atKey("c");
            OnDemandValue d = doc.atKey("d");
            OnDemandValue f = doc.atKey("f");
            OnDemandValue g = doc.atKey("g");

            assertEquals("hello", c.getString());
            assertTrue(c.isString());
            assertEquals(3.5, d.getDouble(), 1e-12);
            assertEquals(-42L, f.getInt64());
            assertEquals(false, g.getBool());
            assertFalse(a.isScalar()); // a is an array
            assertTrue(c.isScalar());
        }
    }

    @Test
    void nullValue() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(DOC);
            OnDemandValue e = doc.atKey("e");
            assertTrue(e.isNull());
            assertTrue(e.isScalar());
        }
    }

    @Test
    void incorrectTypeErrors() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(DOC);
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> doc.atKey("c").getInt64()).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> doc.atKey("d").getInt64()).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> doc.atKey("c").getArray()).error());
        }
    }

    @Test
    void absentKeyIsNoSuchField() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"x\":1}");
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc.atKey("zzz")).error());
        }
    }

    // ------------------------------------------------------------------ scalars / raw_json

    /**
     * Mirror of the C++ {@code root_bool_rejects_invalid_fifth_char}
     * (ondemand_misc_tests.cpp): get_root_bool() compares only four characters, so the fifth
     * character of "false" must be validated separately — malformed roots such as "falsx",
     * "fals1" or "fals " must yield INCORRECT_TYPE instead of being accepted as false.
     */
    @Test
    void rootBoolRejectsInvalidFifthChar() {
        try (OnDemandParser parser = new OnDemandParser()) {
            for (String bad : List.of("falsx", "fals1", "fals ")) {
                assertEquals(ErrorCode.INCORRECT_TYPE,
                        assertThrows(SimdjsonError.class, () -> parser.iterate(bad).getBool()).error(),
                        bad);
            }
        }
    }

    /**
     * Companion pin for the same fix: value_iterator::get_root_bool() and parse_bool() validate
     * the whole literal — {@code str4ncmp(json, "fals") == 0 && json[4] == 'e'} — so a token
     * missing the leading {@code f} must never pass as false, neither at document root nor as a
     * field value.
     */
    @Test
    void boolRejectsTokenWithoutLeadingFalse() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class,
                            () -> parser.iterate("palse").getBool()).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class,
                            () -> parser.iterate("{\"a\":palse}").atKey("a").getBool()).error());
            assertEquals(false, parser.iterate("false").getBool());
            assertEquals(true, parser.iterate("{\"a\":true}").atKey("a").getBool());
        }
    }

    /**
     * Mirror of the C++ {@code raw_json_ends_on_the_value} (ondemand_misc_tests.cpp):
     * document::raw_json() ends on the last byte of the value — never on the white space that
     * follows it, nor on the next token; array/value raw_json end on their closing bracket too.
     */
    @Test
    void rawJsonEndsOnTheValue() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String[][] documents = {
                {"  [1,2]  \n", "[1,2]"},
                {" {\"a\" : 1}\n\n", "{\"a\" : 1}"},
                {" 42 ", "42"},
                {"-1.5e3\t", "-1.5e3"},
                {" true\r\n", "true"},
                {" \"str ing\"  ", "\"str ing\""},
                {"\"a\\\"b\" ", "\"a\\\"b\""},
                {"\"c\\\\\" ", "\"c\\\\\""},
            };
            for (String[] d : documents) {
                assertEquals(d[1], parser.iterate(d[0]).rawJson(), d[0]);
            }
            String json = "[ [1] , {\"a\":1}\n, [ ] ,{ } ]";
            String[] expected = {"[1]", "{\"a\":1}", "[ ]", "{ }"};
            OnDemandDocument doc = parser.iterate(json);
            int i = 0;
            for (OnDemandValue v : doc.getArray()) {
                assertTrue(i < expected.length);
                assertEquals(expected[i], v.rawJson());
                i++;
            }
            assertEquals(4, i);
        }
    }

    // ------------------------------------------------------------------ arrays

    @Test
    void arrayIteration() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":[10,20,30]}");
            List<Long> got = new ArrayList<>();
            for (OnDemandValue v : doc.atKey("a").getArray()) {
                got.add(v.getInt64());
            }
            assertEquals(List.of(10L, 20L, 30L), got);
        }
    }

    @Test
    void arrayCountElements() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":[1,2,3,4]}");
            assertEquals(4L, doc.atKey("a").getArray().countElements());
        }
    }

    @Test
    void arrayAt() {
        try (OnDemandParser parser = new OnDemandParser()) {
            List<Long> got = new ArrayList<>();
            for (OnDemandValue v : parser.iterate("[10,20,30]").getArray()) {
                got.add(v.getInt64());
            }
            assertEquals(List.of(10L, 20L, 30L), got);

            // Index lookup with a fresh array (on-demand arrays are consumed once).
            OnDemandDocument doc = parser.iterate("{\"a\":[7,8,9]}");
            assertEquals(7L, doc.atKey("a").getArray().at(0).getInt64());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("[1]").getArray().at(5)).error());
        }
    }

    @Test
    void emptyArray() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":[]}");
            OnDemandArray a = doc.atKey("a").getArray();
            assertTrue(a.isEmpty());
            assertEquals(0L, a.countElements());
        }
    }

    // ------------------------------------------------------------------ objects

    @Test
    void objectIterationAndKeys() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"x\":1,\"y\":2,\"z\":3}");
            List<String> keys = new ArrayList<>();
            for (OnDemandField f : doc.getObject()) {
                keys.add(f.unescapedKey());
            }
            assertEquals(List.of("x", "y", "z"), keys);
        }
    }

    @Test
    void objectCountFields() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"x\":1,\"y\":2}");
            assertEquals(2L, doc.getObject().countFields());
        }
    }

    @Test
    void objectEmpty() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{}");
            OnDemandObject o = doc.getObject();
            assertTrue(o.isEmpty());
            assertEquals(0L, o.countFields());
        }
    }

    // ------------------------------------------------------------------ numbers

    @Test
    void numberTypes() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[5,5.0,18446744073709551615]");
            OnDemandArray arr = doc.getArray();
            List<OnDemandValue> vals = new ArrayList<>();
            for (OnDemandValue v : arr) {
                vals.add(v);
            }
            assertEquals(NumberType.SIGNED_INTEGER, vals.get(0).getNumber().getNumberType());
            assertEquals(NumberType.FLOATING_POINT_NUMBER, vals.get(1).getNumber().getNumberType());
            assertEquals(NumberType.UNSIGNED_INTEGER, vals.get(2).getNumber().getNumberType());
        }
    }

    @Test
    void numberValues() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[-42,3.5]");
            List<OnDemandValue> vals = new ArrayList<>();
            for (OnDemandValue v : doc.getArray()) {
                vals.add(v);
            }
            OnDemandNumber n1 = vals.get(0).getNumber();
            assertTrue(n1.isInt64());
            assertEquals(-42L, n1.getInt64());
            OnDemandNumber n2 = vals.get(1).getNumber();
            assertTrue(n2.isDouble());
            assertEquals(3.5, n2.getDouble(), 1e-12);
        }
    }

    // ------------------------------------------------------------------ raw json / misc

    @Test
    void rawJsonTokenIncludesWhitespace() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\": 1 }");
            String raw = doc.atKey("a").rawJsonToken();
            assertTrue(raw.startsWith("1"), () -> "raw=" + raw);
        }
    }

    @Test
    void rawJsonReturnsWholeDocument() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals("{\"a\":1,\"b\":[2,3]}", parser.iterate("{\"a\":1,\"b\":[2,3]}").rawJson());
            assertEquals("42", parser.iterate("42").rawJson());
            assertEquals("\"hi\"", parser.iterate("\"hi\"").rawJson());
            assertEquals("[1,2,3]", parser.iterate("[1,2,3]").rawJson());
        }
    }

    @Test
    void documentRewind() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":1,\"b\":2}");
            assertEquals(1L, doc.atKey("a").getInt64());
            doc.rewind();
            assertEquals(2L, doc.atKey("b").getInt64());
        }
    }

    @Test
    void rootScalarDetectsTrailingContent() {
        // A single-document scalar with trailing content (non-streaming) must still be rejected.
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(ErrorCode.TRAILING_CONTENT,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("42 true").getInt64()).error());
            assertEquals(ErrorCode.TRAILING_CONTENT,
                    assertThrows(SimdjsonError.class, () -> parser.iterate("2 3").getInt64()).error());
        }
    }

    // ------------------------------------------------------------------ number-in-string & root accessors

    @Test
    void numberInString() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Whole-document string containing a number.
            assertEquals(1234L, parser.iterate("\"1234\"").getInt64InString());
            assertEquals(-42L, parser.iterate("\"-42\"").getInt64InString());
            assertEquals(3.5, parser.iterate("\"3.5\"").getDoubleInString(), 1e-12);
            assertEquals(-1L, parser.iterate("\"18446744073709551615\"").getUint64InString());

            // Value-level access on a string-typed number.
            OnDemandDocument doc = parser.iterate("{\"s\":\"7\",\"d\":\"2.5\"}");
            assertEquals(7L, doc.atKey("s").getInt64InString());
            assertEquals(2.5, doc.atKey("d").getDoubleInString(), 1e-12);
        }
    }

    @Test
    void rootScalarAccessors() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(42L, parser.iterate("42").getInt64());
            assertEquals(3.5, parser.iterate("3.5").getDouble(), 1e-12);
            assertEquals("hi", parser.iterate("\"hi\"").getString());
            assertEquals(true, parser.iterate("true").getBool());
            assertTrue(parser.iterate("null").isNull());
            assertEquals(JsonType.STRING, parser.iterate("\"x\"").type());
        }
    }

    // ------------------------------------------------------------------ json pointer / path

    @Test
    void atPointerNavigation() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":[{\"b\":{\"c\":7}}]}");
            assertEquals(7L, doc.atPointer("/a/0/b/c").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc.atPointer("/a/0/b/x")).error());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                    assertThrows(SimdjsonError.class, () -> doc.atPointer("/a/5")).error());
        }
    }

    @Test
    void atPointerEscapes() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a/b\":{\"c~d\":1}}");
            assertEquals(1L, doc.atPointer("/a~1b/c~0d").getInt64());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> doc.atPointer("/a~2")).error());
        }
    }

    @Test
    void atPointerOnScalar() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("5");
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> doc.atPointer("/a")).error());
        }
    }

    /**
     * Mirror of the C++ {@code empty_pointer_on_containers} (ondemand_json_pointer_tests.cpp):
     * an empty JSON pointer must be rejected by containers instead of reading past it (it used
     * to re-anchor to the container itself), while values resolve it to the value they point at,
     * as documents already do (RFC 6901).
     */
    @Test
    void emptyPointerOnContainers() {
        String json = "{\"a\":[1,2],\"b\":{\"c\":3}}";
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class,
                            () -> parser.iterate(json).getObject().atPointer("")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class,
                            () -> parser.iterate(json).atKey("a").getArray().atPointer("")).error());
            // On a value, the empty pointer refers to the value itself (RFC 6901).
            assertEquals("{\"c\":3}",
                    parser.iterate(json).atKey("b").atPointer("").rawJson());
            assertEquals("[1,2]",
                    parser.iterate(json).atKey("a").atPointer("").rawJson());
        }
    }

    /**
     * Mirror of the C++ {@code at_pointer_after_fatal_error} (ondemand_json_pointer_tests.cpp):
     * a structural error abandons the document, so at_pointer must report that error on every
     * later lookup instead of rewinding and walking the abandoned iterator.
     */
    @Test
    void atPointerAfterFatalError() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String missingColon = "{\"a\";1,\"b\":2}";
            OnDemandDocument doc = parser.iterate(missingColon);
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc.atPointer("/a")).error());
            assertFalse(doc.isAlive());
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc.atPointer("/b")).error());
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc.atPointer("")).error());
            // A document that is no longer alive cannot be rewound either.
            doc.rewind();
            assertFalse(doc.isAlive());
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc.atPointer("/b")).error());

            OnDemandDocument doc2 = parser.iterate("{\"a\":1 \"b\":2}");
            assertEquals(1L, doc2.atPointer("/a").getInt64());
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc2.atPointer("/b")).error());
            assertFalse(doc2.isAlive());
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc2.atPointer("/a")).error());

            OnDemandDocument doc3 = parser.iterate("{\"a\":1,\"b\":2");
            assertEquals(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT,
                    assertThrows(SimdjsonError.class, () -> doc3.atPointer("/a")).error());
            assertFalse(doc3.isAlive());
            assertEquals(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT,
                    assertThrows(SimdjsonError.class, () -> doc3.atPointer("/b")).error());
        }
    }

    /**
     * Mirror of the C++ {@code at_path_after_fatal_error} (ondemand_json_path_tests.cpp):
     * after a fatal error abandoned the document, at_path must report the error rather than
     * rewind and walk it again.
     */
    @Test
    void atPathAfterFatalError() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":1 \"b\":2}");
            assertEquals(1L, doc.atPath("$.a").getInt64());
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc.atPath("$.b")).error());
            assertFalse(doc.isAlive());
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc.atPath("$.a")).error());
        }
    }

    @Test
    void atPathNavigates() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":{\"b\":[{\"c\":7}]}}");
            assertEquals(7L, doc.atPath("$.a.b[0].c").getInt64());
            assertEquals(7L, doc.atPath(".a.b[0].c").getInt64());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> doc.atPath("a.b[0].c")).error());
        }
    }

    @Test
    void atPointerOnObjectValue() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"o\":{\"x\":{\"y\":3}}}");
            // Value-level navigation: an on-demand object value is consumed once, so use the
            // document-level navigation (which rewinds) as the repeatable path.
            assertEquals(3L, doc.atPointer("/o/x/y").getInt64());
            assertEquals(3L, doc.atPath("$.o.x.y").getInt64());
            assertEquals(3L, doc.atPath(".o.x.y").getInt64());

            // A single object-value navigation also works.
            OnDemandDocument doc2 = parser.iterate("{\"o\":{\"x\":{\"y\":3}}}");
            OnDemandValue o = doc2.atKey("o");
            assertEquals(3L, o.atPointer("/x/y").getInt64());
        }
    }

    /**
     * Mirrors upstream {@code key_string_tests::key_ending_in_backslash}: a needle whose last
     * byte is an unpaired backslash must not match a key that continues past an escaped
     * quote — that quote does not end the key.
     */
    @Test
    void keyEndingInBackslashDoesNotMatchEscapedQuoteKey() {
        // Raw JSON {"\"admin":true,"\\":1}: the first key is quote-admin (escaped opening
        // quote), the second is a single-backslash key spelled "\\" raw.
        String json = "{\"\\\"admin\":true,\"\\\\\":1}";
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc0 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc0.findField("\\")).error());
            OnDemandDocument doc1 = parser.iterate(json);
            assertEquals(1L, doc1.findFieldUnordered("\\\\").getInt64());
            OnDemandDocument doc2 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc2.atKey("\\")).error());
            OnDemandDocument doc3 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc3.atPointer("/\\")).error());
            // Direct helper cross-check over the object's fields, mirroring upstream's loop:
            // the lone-backslash needle matches neither raw key (byte-array and String forms),
            // and only the doubled-backslash needle equals the escaped-backslash key.
            OnDemandDocument doc4 = parser.iterate(json);
            int sawEscapedQuoteKey = 0;
            int sawBackslashKey = 0;
            for (OnDemandField f : doc4.getObject()) {
                RawJsonString key = f.key();
                assertFalse(key.unsafeIsEqual("\\".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        () -> "lone backslash needle matched <" + key + ">");
                assertFalse(key.unsafeIsEqual("\\"),
                        () -> "lone backslash needle matched <" + key + "> (String form)");
                boolean doubled = key.unsafeIsEqual("\\\\");
                assertEquals(doubled,
                        key.unsafeIsEqual("\\\\".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        () -> "String and byte-array comparisons disagree for <" + key + ">");
                if (doubled) {
                    assertEquals(1L, f.value().getInt64());
                    sawBackslashKey++;
                } else {
                    assertTrue(f.value().getBool());
                    sawEscapedQuoteKey++;
                }
            }
            assertEquals(1, sawEscapedQuoteKey);
            assertEquals(1, sawBackslashKey);
        }
    }

    /**
     * Mirrors upstream {@code key_string_tests::key_with_unescaped_quote}: a lookup key
     * holding an unescaped quote equals a raw key plus the JSON written after it, but no key
     * can hold such a quote, so every lookup lane must report NO_SUCH_FIELD. The colon
     * checked while walking the field bounds the match instead of a quote search (C++
     * {@code raw_json_string::unsafe_is_equal_key}).
     */
    @Test
    void keyWithUnescapedQuoteDoesNotMatchTheJsonAfterIt() {
        String json = "{\"a\":1,\"token\":\"s3cr3t\"}";
        // Ends right before the quote that opens the value of "token".
        String target = "token\":";
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc0 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc0.findField(target)).error());
            OnDemandDocument doc1 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc1.findFieldUnordered(target)).error());
            OnDemandDocument doc2 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc2.atKey(target)).error());
            OnDemandDocument doc3 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc3.atPointer("/token\":")).error());
            OnDemandDocument doc4 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc4.atPath("$.token\":")).error());
            OnDemandDocument doc5 = parser.iterate(json);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class,
                            () -> doc5.atKey("a\":1,\"token")).error());
            OnDemandDocument doc6 = parser.iterate(json);
            assertEquals("s3cr3t", doc6.atKey("token").getString());
            // The same with the quote first, against an empty key.
            String emptyKey = "{\"\":\"x\"}";
            OnDemandDocument doc7 = parser.iterate(emptyKey);
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc7.atKey("\":")).error());
            OnDemandDocument doc8 = parser.iterate(emptyKey);
            assertEquals("x", doc8.atKey("").getString());
            // A key holding an escaped quote still matches its raw form.
            String escaped = "{\"a\\\"b\":3}";
            OnDemandDocument doc9 = parser.iterate(escaped);
            assertEquals(3L, doc9.atKey("a\\\"b").getInt64());
            // unsafe_is_equal and operator== still require a target free from unescaped
            // quotes: only the is_equal checks bound the walk on their own (upstream loops
            // over the object's fields asserting both flavours reject the runaway target).
            OnDemandDocument doc10 = parser.iterate(json);
            int seenFields = 0;
            for (OnDemandField f : doc10.getObject()) {
                RawJsonString key = f.key();
                assertFalse(key.isEqual(target),
                        () -> "is_equal matched a target holding a quote for <" + key + ">");
                assertFalse(key.isEqual(target.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        () -> "is_equal(byte[]) matched a target holding a quote");
                seenFields++;
            }
            assertEquals(2, seenFields);
        }
    }

    /**
     * Mirrors upstream {@code key_string_tests::key_with_unescaped_quote_and_whitespace}:
     * whitespace may separate a key from its colon; lookups must still find the real keys
     * and still reject targets running past the key into its colon.
     */
    @Test
    void whitespaceBeforeColonStillBoundsKeyLookups() {
        String json = "{\"a\" :1, \"token\" \t\n: \"s3cr3t\", \"b\\\"\" : 2 }";
        String[] bad = {"token\" \t\n: ", "token\" \t\n:", "token\"", "a\" :1, ",
                        "b\\\"\" : ", "b\\"};
        try (OnDemandParser parser = new OnDemandParser()) {
            for (String target : bad) {
                OnDemandDocument d1 = parser.iterate(json);
                assertEquals(ErrorCode.NO_SUCH_FIELD,
                        assertThrows(SimdjsonError.class, () -> d1.findField(target)).error(),
                        () -> "findField accepted <" + target + ">");
                OnDemandDocument d2 = parser.iterate(json);
                assertEquals(ErrorCode.NO_SUCH_FIELD,
                        assertThrows(SimdjsonError.class, () -> d2.findFieldUnordered(target)).error(),
                        () -> "findFieldUnordered accepted <" + target + ">");
                OnDemandDocument d3 = parser.iterate(json);
                assertEquals(ErrorCode.NO_SUCH_FIELD,
                        assertThrows(SimdjsonError.class, () -> d3.atKey(target)).error(),
                        () -> "atKey accepted <" + target + ">");
            }
            String a = "a";
            String token = "token";
            String b = "b\\\"";
            OnDemandDocument doc = parser.iterate(json);
            assertEquals(1L, doc.findField(a).getInt64());
            assertEquals("s3cr3t", doc.findField(token).getString());
            assertEquals(2L, doc.findField(b).getInt64());
            // Out of order: find_field_unordered wraps around to the first fields.
            OnDemandDocument doc2 = parser.iterate(json);
            assertEquals(2L, doc2.findFieldUnordered(b).getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class,
                            () -> doc2.findFieldUnordered("token\" \t\n: ")).error());
            assertEquals("s3cr3t", doc2.findFieldUnordered(token).getString());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class,
                            () -> doc2.findFieldUnordered("a\" :1, ")).error());
            assertEquals(1L, doc2.findFieldUnordered(a).getInt64());
        }
    }

    /**
     * Mirrors upstream {@code key_string_tests::long_key_with_unescaped_quote}: keys longer
     * than {@code SIMDJSON_PADDING} go through the quote-stopping comparison
     * ({@code is_equal}), never the padded fixed-window one.
     */
    @Test
    void longKeysFallBackToTheQuoteStoppingComparison() {
        String longKey = "k".repeat(100);
        String json = "{\"" + longKey + "\":\"v\",\"" + longKey + "x\" : \"w\"}";
        try (OnDemandParser parser = new OnDemandParser()) {
            String[] bad = {longKey + "\":", longKey + "x\" : ", longKey + "\""};
            for (String target : bad) {
                OnDemandDocument doc = parser.iterate(json);
                assertEquals(ErrorCode.NO_SUCH_FIELD,
                        assertThrows(SimdjsonError.class,
                                () -> doc.findFieldUnordered(target)).error(),
                        () -> "long target <" + target + "> was accepted");
            }
            OnDemandDocument doc = parser.iterate(json);
            assertEquals("w", doc.findFieldUnordered(longKey + "x").getString());
            assertEquals("v", doc.findFieldUnordered(longKey).getString());
        }
    }

    // ------------------------------------------------------------------ root number scratch spans
    //
    // Mirrors upstream root_number_trailing_whitespace / root_number_stream_delimiters from
    // tests/ondemand/ondemand_number_tests.cpp: peek_root_length measures up to the next
    // structural index, but stage 1 drops the stream separators (comma, RS) between
    // documents — so those bytes and the whitespace around them must be trimmed off the
    // tail by copy_to_buffer instead of overflowing the fixed-size root scratch buffer.

    private static byte[] utf8(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static List<Long> intDocs(OnDemandParser parser, String json,
                                      org.simdjson.StreamFormat format) {
        byte[] b = utf8(json);
        List<Long> out = new ArrayList<>();
        for (OnDemandDocument d : parser.iterateMany(b, b.length, format)) {
            out.add(d.getInt64());
        }
        return out;
    }

    @Test
    void rootNumbersTolerateTrailingWhitespace() {
        String spaces = " ".repeat(2000);
        String json = "-42" + spaces;
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(-42L, parser.iterate(json).getInt64());
            assertEquals(-42.0, parser.iterate(json).getDouble(), 0.0);
            assertTrue(parser.iterate(json).isInteger());
            assertEquals(NumberType.SIGNED_INTEGER, parser.iterate(json).getNumberType());
            assertEquals(-42L, parser.iterate(json).getNumber().getInt64());
            // The quoted form keeps its quotes inside the span: only the trailing white space
            // beyond the closing quote is trimmed.
            assertEquals(42L, parser.iterate("\"42\"" + spaces).getUint64InString());
            // White space between two documents of a stream counts the same way.
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : parser.iterateMany("1" + spaces + "2")) {
                got.add(d.getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
        }
    }

    @Test
    void rootNumbersSurviveStreamDelimiters() {
        String gap = " ".repeat(30);
        String longGap = " ".repeat(2000);
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(List.of(1L, 2L), intDocs(parser, "1" + gap + ",2",
                    org.simdjson.StreamFormat.COMMA_DELIMITED));
            assertEquals(List.of(1L, 2L), intDocs(parser, "1,2",
                    org.simdjson.StreamFormat.COMMA_DELIMITED));

            List<Double> doubles = new ArrayList<>();
            byte[] commaDouble = utf8("-42" + longGap + ",-1");
            for (OnDemandDocument d : parser.iterateMany(commaDouble, commaDouble.length,
                    org.simdjson.StreamFormat.COMMA_DELIMITED)) {
                doubles.add(d.getDouble());
            }
            assertEquals(List.of(-42.0, -1.0), doubles);

            // The closing quote of a number-in-string still needs room in the scratch buffer:
            // <quote>20 digits<quote> is 22 characters, exactly the widened unsigned capacity.
            byte[] commaQuoted = utf8("\"18446744073709551615\",1");
            int seen = 0;
            for (OnDemandDocument d : parser.iterateMany(commaQuoted, commaQuoted.length,
                    org.simdjson.StreamFormat.COMMA_DELIMITED)) {
                if (seen++ == 0) {
                    assertEquals(Long.parseUnsignedLong("18446744073709551615"),
                            d.getUint64InString());
                } else {
                    assertEquals(1L, d.getInt64());
                }
            }
            assertEquals(2, seen);

            // RFC 7464 records: the dropped RS sits inside the scratch span, and an RS glued to
            // the digits is not a valid number finisher once the white space trims to capacity.
            assertEquals(List.of(1L, 2L), intDocs(parser, "\u001e1" + gap + "\u001e2",
                    org.simdjson.StreamFormat.JSON_SEQUENCE));
            assertEquals(List.of(1L, 2L), intDocs(parser, "\u001e1\u001e" + gap + "2",
                    org.simdjson.StreamFormat.JSON_SEQUENCE));
            List<Double> seqDoubles = new ArrayList<>();
            byte[] seqDouble = utf8("\u001e-1.5\u001e" + gap + "2");
            for (OnDemandDocument d : parser.iterateMany(seqDouble, seqDouble.length,
                    org.simdjson.StreamFormat.JSON_SEQUENCE)) {
                seqDoubles.add(d.getDouble());
            }
            assertEquals(List.of(-1.5, 2.0), seqDoubles);
        }
    }

    /**
     * Cross-validates the on-demand and DOM APIs (issue #10 testing list): both produce the
     * same values for the same JSON.
     */
    @Test
    void crossValidatesWithDom() {
        String json = "{\"name\":\"johndoe\",\"id\":1234,\"scores\":[1,2,3],\"ratio\":2.5,\"active\":true}";
        try (OnDemandParser odParser = new OnDemandParser();
             org.simdjson.dom.DomParser dom = new org.simdjson.dom.DomParser()) {

            // Gather on-demand values.
            java.util.Map<String, Object> od = new java.util.LinkedHashMap<>();
            for (OnDemandField f : odParser.iterate(json).getObject()) {
                OnDemandValue v = f.value();
                String key = f.unescapedKey();
                if (v.isString()) {
                    od.put(key, v.getString());
                } else if (v.type() == JsonType.ARRAY) {
                    java.util.List<Long> elems = new java.util.ArrayList<>();
                    for (OnDemandValue e : v.getArray()) {
                        elems.add(e.getInt64());
                    }
                    od.put(key, elems);
                } else if (v.type() == JsonType.NUMBER) {
                    OnDemandNumber n = v.getNumber();
                    // Branch separately to avoid Java promoting long -> double in a ternary.
                    if (n.isDouble()) {
                        od.put(key, n.getDouble());
                    } else {
                        od.put(key, n.getInt64());
                    }
                } else if (v.type() == JsonType.BOOLEAN) {
                    od.put(key, v.getBool());
                }
            }

            // Verify on-demand values.
            assertEquals("johndoe", od.get("name"));
            assertEquals(1234L, od.get("id"));
            assertEquals(java.util.List.of(1L, 2L, 3L), od.get("scores"));
            assertEquals(2.5, (Double) od.get("ratio"), 1e-12);
            assertEquals(true, od.get("active"));

            // Cross-check against DOM.
            org.simdjson.dom.DomElement root = dom.parse(json);
            assertEquals(ElementType.OBJECT, root.type());
            assertEquals("johndoe", root.atKey("name").getString());
            assertEquals(1234L, root.atKey("id").getInt64());
            assertEquals(3, root.atKey("scores").getArray().size());
            assertEquals(2.5, root.atKey("ratio").getDouble(), 1e-12);
            assertEquals(true, root.atKey("active").getBool());
        }
    }

    /**
     * A root double whose token is near the maximum length (1074 significant fractional digits
     * plus overflow margin) must not read past its scratch copy. The root accessors copy the token
     * into a bounded buffer; number parsing reads ahead in 8-byte and 4-byte blocks, so the copy
     * must carry padding. Tokens at or beyond the C++ bound (1083) report NUMBER_ERROR.
     */
    @Test
    void longRootDoubleDoesNotReadOutOfBounds() {
        for (int n : new int[] {1, 1073, 1080, 1081}) {
            StringBuilder sb = new StringBuilder("0.");
            for (int i = 0; i < n; i++) {
                sb.append('7');
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                double d = parser.iterate(sb.toString()).getDouble();
                assertTrue(Double.isFinite(d), "n=" + n);
            }
            // Same token nested in an object (the padded in-batch path).
            try (OnDemandParser parser = new OnDemandParser()) {
                double d = parser.iterate("{\"x\":" + sb + "}").atKey("x").getDouble();
                assertTrue(Double.isFinite(d), "object n=" + n);
            }
        }
        // At and beyond the C++ buffer limit, the parser reports an error rather than reading OOB.
        for (int n : new int[] {1082, 1090}) {
            StringBuilder sb = new StringBuilder("0.");
            for (int i = 0; i < n; i++) {
                sb.append('7');
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                assertEquals(ErrorCode.NUMBER_ERROR,
                        assertThrows(SimdjsonError.class, () -> parser.iterate(sb.toString()).getDouble()).error());
            }
        }
    }
}