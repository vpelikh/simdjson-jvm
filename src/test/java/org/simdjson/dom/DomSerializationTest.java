package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.dom.ElementType;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Serialization tests for the DOM ({@link DomElement#toJsonString()},
 * {@link org.simdjson.dom.DomSerialization}, issue #13).
 *
 * <p>The DOM re-serializes from the parsed tape, so numbers are emitted in canonical form
 * ({@code ToChars}) and non-control Unicode is emitted unescaped. Containers are compact
 * (minified), iteration order and duplicate keys are preserved, and the result is valid JSON
 * that re-parses to an equivalent DOM.
 *
 * <p>Parser-backed DOM elements are only valid while the parser is open, so every test keeps
 * the parser in scope for the whole assertion.
 */
class DomSerializationTest {

    // ------------------------------------------------------------------ scalars

    @Test
    void integerScalars() {
        assertSerialize("0", "0");
        assertSerialize("42", "42");
        assertSerialize("-42", "-42");
        assertSerialize("9223372036854775807", "9223372036854775807");
        assertSerialize("-9223372036854775808", "-9223372036854775808");
    }

    @Test
    void uint64Scalar() {
        withParser(parser -> {
            // Above Long.MAX_VALUE: stored as UINT64 and re-emitted as unsigned decimal.
            DomElement e = parser.parse("18446744073709551615");
            assertEquals(ElementType.UINT64, e.type());
            assertEquals("18446744073709551615", e.toJsonString());
            assertEquals(-1L, e.getUint64());
            return null;
        });
    }

    @Test
    void doubleScalarsAreCanonical() {
        assertSerialize("3.5", "3.5");
        assertSerialize("0.5", "0.5");
        assertSerialize("-0.5", "-0.5");
        assertSerialize("0.1", "0.1");
        // Integral doubles keep the ".0"; exponent notation is renormalised by ToChars.
        assertSerialize("3.0", "3.0");
        assertSerialize("1e3", "1000.0");
        assertSerialize("1e23", "1.0E23");
        assertSerialize("-0.0", "-0.0");
    }

    @Test
    void bigintScalarWithNumberAsString() {
        try (DomParser parser = new DomParser()) {
            parser.numberAsString(true);
            DomElement e = parser.parse("123456789012345678901234567890");
            assertEquals(ElementType.BIGINT, e.type());
            assertEquals("123456789012345678901234567890", e.getBigint());
            assertEquals("123456789012345678901234567890", e.toJsonString());

            DomElement obj = parser.parse("{\"big\":123456789012345678901234567890}");
            assertEquals("{\"big\":123456789012345678901234567890}", obj.toJsonString());
        }
    }

    /**
     * A big integer whose digit run is followed by a non-structural, non-whitespace character is a
     * malformed token and must be rejected, just as it is for numbers that fit in 64 bits.
     */
    @Test
    void bigintRejectsTrailingGarbage() {
        try (DomParser parser = new DomParser()) {
            parser.numberAsString(true);
            assertThrows(SimdjsonError.class, () -> parser.parse("{\"val\":123456789012345678901x}"));
            assertThrows(SimdjsonError.class, () -> parser.parse("{\"val\":-123456789012345678901x}"));
            assertThrows(SimdjsonError.class, () -> parser.parse("123456789012345678901x"));
            // A well-formed big integer terminated by a structural character is still accepted.
            assertEquals(ElementType.BIGINT,
                    parser.parse("{\"val\":123456789012345678901}").atKey("val").type());
        }
    }

    @Test
    void stringScalarsAreEscaped() {
        assertSerialize("\"hello\"", "\"hello\"");
        assertSerialize("\"\"", "\"\"");
        assertSerialize("\"a\\\"b\"", "\"a\\\"b\"");
        assertSerialize("\"a\\\\b\"", "\"a\\\\b\"");
        assertSerialize("\"a\\nb\"", "\"a\\nb\"");
        assertSerialize("\"a\\tb\"", "\"a\\tb\"");
        assertSerialize("\"a\\rb\"", "\"a\\rb\"");
        assertSerialize("\"a\\bb\"", "\"a\\bb\"");
        assertSerialize("\"a\\fb\"", "\"a\\fb\"");
        assertSerialize("\"\\u0000\"", "\"\\u0000\"");
        assertSerialize("\"\\u001f\"", "\"\\u001f\"");
    }

    @Test
    void unicodeIsEmittedUnescapedForNonControlChars() {
        withParser(parser -> {
            // \u00e9 and \u20ac are copied verbatim; the surrogate pair is also copied verbatim.
            assertEquals("\"caf\u00e9\"", parser.parse("\"caf\\u00e9\"").toJsonString());
            assertEquals("\"\u20ac\"", parser.parse("\"\\u20ac\"").toJsonString());
            assertEquals("\"\uD83D\uDE00\"", parser.parse("\"\\ud83d\\ude00\"").toJsonString());
            // A raw (already UTF-8) two-byte character survives unchanged.
            assertEquals("\"caf\u00e9\"", parser.parse("\"caf\u00e9\"").toJsonString());
            return null;
        });
    }

    @Test
    void boolAndNullScalars() {
        assertSerialize("true", "true");
        assertSerialize("false", "false");
        assertSerialize("null", "null");
    }

    // ------------------------------------------------------------------ arrays

    @Test
    void emptyArray() {
        assertSerialize("[]", "[]");
        assertSerialize("[ ]", "[]");
    }

    @Test
    void arrayOfScalars() {
        assertSerialize("[1,2,3]", "[1,2,3]");
        assertSerialize("[null,true,false,\"s\",5,5.0]", "[null,true,false,\"s\",5,5.0]");
    }

    @Test
    void nestedArrays() {
        assertSerialize("[[1,2],[3],[4,[5]]]", "[[1,2],[3],[4,[5]]]");
        assertSerialize("[[[[[1]]]]]", "[[[[[1]]]]]");
    }

    @Test
    void arrayViaDomArraySerializer() {
        withParser(parser -> {
            DomArray arr = parser.parse("[1,2,3]").getArray();
            assertEquals("[1,2,3]", DomSerialization.serialize(arr));
            return null;
        });
    }

    @Test
    void arrayBeyondSerializerMaxDepthUsesRecursivePath() {
        // DomSerializer switches to a recursive container dump at depth 16; ensure a deeply
        // nested array still serializes correctly across that boundary.
        StringBuilder json = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            json.append('[');
        }
        json.append("7");
        for (int i = 0; i < 40; i++) {
            json.append(']');
        }
        assertSerialize(json.toString(), json.toString());
    }

    // ------------------------------------------------------------------ objects

    @Test
    void emptyObject() {
        assertSerialize("{}", "{}");
        assertSerialize("{ }", "{}");
    }

    @Test
    void objectPreservesOrder() {
        assertSerialize("{\"b\":2,\"a\":1}", "{\"b\":2,\"a\":1}");
        assertSerialize("{\"x\":1,\"y\":2,\"z\":3}", "{\"x\":1,\"y\":2,\"z\":3}");
    }

    @Test
    void objectWithNestingAndMixedTypes() {
        String in = "{\"a\":[1,2,{\"b\":true}],\"c\":\"hello\",\"d\":3.5,\"e\":null,\"f\":-42,\"g\":false}";
        assertSerialize(in, in);
        assertSerialize("{\"nested\":{\"deep\":{\"deeper\":[1,2,3]}}}",
                "{\"nested\":{\"deep\":{\"deeper\":[1,2,3]}}}");
    }

    @Test
    void objectEscapesKeysAndValues() {
        withParser(parser -> {
            // The key's escapes are re-encoded; the value's Unicode is emitted verbatim.
            assertEquals("{\"a\\nb\":\"x\\\"y\"}",
                    parser.parse("{\"a\\nb\":\"x\\\"y\"}").toJsonString());
            assertEquals("{\"k\":\"caf\u00e9\"}",
                    parser.parse("{\"k\":\"caf\\u00e9\"}").toJsonString());
            return null;
        });
    }

    @Test
    void objectViaDomObjectSerializer() {
        withParser(parser -> {
            DomObject obj = parser.parse("{\"a\":1,\"b\":[2,3]}").getObject();
            assertEquals("{\"a\":1,\"b\":[2,3]}", DomSerialization.serialize(obj));
            return null;
        });
    }

    @Test
    void duplicateKeysArePreserved() {
        // simdjson preserves duplicate object keys in tape order.
        assertSerialize("{\"a\":1,\"a\":2}", "{\"a\":1,\"a\":2}");
    }

    @Test
    void minifyIsAliasForToJsonString() {
        withParser(parser -> {
            DomElement e = parser.parse(" { \"a\" : [ 1 , 2 ] } ");
            assertEquals(e.toJsonString(), e.minify());
            assertEquals("{\"a\":[1,2]}", e.minify());
            return null;
        });
    }

    // ------------------------------------------------------------------ free functions

    @Test
    void domSerializationFreeFunctions() {
        withParser(parser -> {
            DomElement e = parser.parse("[1,{\"a\":2}]");
            assertEquals("[1,{\"a\":2}]", DomSerialization.serialize(e));
            assertEquals("[1,{\"a\":2}]", DomSerialization.toJsonString(e));
            return null;
        });
    }

    @Test
    void uninitializedElementThrows() {
        DomElement e = new DomElement();
        SimdjsonError err = assertThrows(SimdjsonError.class, e::toJsonString);
        assertEquals(ErrorCode.UNEXPECTED_ERROR, err.error());
    }

    // ------------------------------------------------------------------ round trips

    @Test
    void parseSerializeParseIsStable() {
        List<String> docs = List.of(
                // scalars
                "5", "-42", "18446744073709551615", "9223372036854775807",
                "-9223372036854775808", "3.5", "0.5", "-0.5", "3.0", "0.1",
                "\"hello\"", "\"\"", "\"a\\n\\\"b\\\\c\"", "\"caf\\u00e9\\u20ac\"",
                "true", "false", "null",
                // arrays
                "[]", "[1,2,3]", "[[1,2],[3],[4,[5]]]",
                "[null,true,false,\"s\",5,5.0]",
                // objects
                "{}", "{\"a\":1,\"b\":2}",
                "{\"a\":[1,2,{\"b\":true}],\"c\":\"hello\",\"d\":3.5,\"e\":null,\"f\":-42,\"g\":false}",
                "{\"nested\":{\"deep\":{\"deeper\":[1,2,3]}}}",
                "{\"escaped\":\"a\\n\\\"b\\\\c\\u00e9\"}",
                "{\"whole\":3.0,\"half\":0.5,\"neg\":-0.5}",
                "{\"a\":[1,[2,[3,[4]]]],\"b\":{\"c\":{\"d\":{}}}}",
                "{\"dup\":1,\"dup\":2}",
                "{\"u\":18446744073709551615,\"i\":9223372036854775807}",
                " [ {\"a\" : 1 } , { \"b\" : [ true , null ] } ] "
        );
        try (DomParser parser = new DomParser()) {
            for (String json : docs) {
                // Capture both spellings of the first parse before re-parsing invalidates it.
                String text;
                String firstCanonical;
                {
                    DomElement first = parser.parse(json);
                    text = first.toJsonString();
                    firstCanonical = canonical(first);
                }
                DomElement second = parser.parse(text);
                // Re-serializing the reparsed DOM must be textually identical (a fixed point).
                assertEquals(text, second.toJsonString(),
                        "serialize->parse->serialize drift for " + json);
                // And the canonical trees must be equivalent.
                assertEquals(firstCanonical, canonical(second),
                        "tree changed after round-trip for " + json);
            }
        }
    }

    @Test
    void serializeOutputIsValidJsonForEveryScalarType() {
        List<String> docs = List.of(
                "0", "-1", "18446744073709551615", "3.5", "1e23",
                "\"a\\nb\"", "true", "false", "null", "[]", "{}",
                "[1,\"a\",true,null,2.5]", "{\"k\":[{\"n\":null}]}"
        );
        try (DomParser parser = new DomParser()) {
            for (String json : docs) {
                String text = parser.parse(json).toJsonString();
                // Must not throw, must be non-empty, must re-parse.
                DomElement reparsed = parser.parse(text);
                assertFalse(reparsed.isNull() && !json.trim().equals("null"),
                        "unexpected null for " + json);
                assertTrue(text.length() >= 1, "empty serialization for " + json);
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void withParser(Function<DomParser, Void> body) {
        try (DomParser parser = new DomParser()) {
            body.apply(parser);
        }
    }

    private static void assertSerialize(String json, String expected) {
        withParser(parser -> {
            DomElement e = parser.parse(json);
            assertEquals(expected, e.toJsonString(), "serializing " + json);
            return null;
        });
    }

    /** Reduce a DOM element to a canonical, type-tagged textual form (cross-validation style). */
    private static String canonical(DomElement el) {
        return switch (el.type()) {
            case ARRAY -> {
                List<String> items = new ArrayList<>();
                for (DomElement child : el.getArray()) {
                    items.add(canonical(child));
                }
                yield "[" + String.join(",", items) + "]";
            }
            case OBJECT -> {
                List<String> fields = new ArrayList<>();
                for (var pair : el.getObject()) {
                    fields.add("\"" + pair.key() + "\":" + canonical(pair.value()));
                }
                yield "{" + String.join(",", fields) + "}";
            }
            case STRING -> "\"" + el.getString() + "\"";
            case INT64 -> "i:" + el.getInt64();
            case UINT64 -> "u:" + Long.toUnsignedString(el.getUint64());
            case DOUBLE -> "d:" + Double.doubleToRawLongBits(el.getDouble());
            case BIGINT -> "bi:" + el.getBigint();
            case BOOL -> "b:" + el.getBool();
            case NULL_VALUE -> "null";
        };
    }
}