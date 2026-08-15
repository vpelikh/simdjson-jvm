package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Serialization tests for the on-demand API ({@link OnDemandValue#toJsonString()},
 * {@link OnDemandDocument#toJsonString()}, {@link OnDemandArray#toJsonString()},
 * {@link OnDemandObject#toJsonString()} and {@link OnDemandSerialization}, issue #13).
 *
 * <p>Unlike the DOM serializer, on-demand {@code toJsonString} is <em>raw</em>: it copies the
 * original input bytes, preserving number spelling and interior whitespace, and only trims the
 * whitespace enclosing the value. It consumes the value and does not fully validate it.
 */
class OnDemandSerializationTest {

    // ------------------------------------------------------------------ scalars

    @Test
    void scalarDocuments() {
        assertDocument("5", "5");
        assertDocument("-42", "-42");
        assertDocument("9223372036854775807", "9223372036854775807");
        assertDocument("18446744073709551615", "18446744073709551615");
        assertDocument("3.5", "3.5");
        assertDocument("0.1", "0.1");
        // Raw spelling is preserved, including integral notation and exponents.
        assertDocument("3.0", "3.0");
        assertDocument("1e3", "1e3");
        assertDocument("1e23", "1e23");
        assertDocument("\"hello\"", "\"hello\"");
        assertDocument("\"a\\nb\"", "\"a\\nb\"");
        assertDocument("true", "true");
        assertDocument("false", "false");
        assertDocument("null", "null");
    }

    @Test
    void enclosingWhitespaceIsTrimmed() {
        assertDocument("  5  ", "5");
        assertDocument("\n\t 42 \r\n", "42");
        assertDocument("  \"hi\"  ", "\"hi\"");
        assertDocument("  true ", "true");
        assertDocument("  [1,2]  ", "[1,2]");
        assertDocument("  {\"a\":1}  ", "{\"a\":1}");
    }

    @Test
    void bigIntegerPreservesRawDigits() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"big\":123456789012345678901234567890}");
            OnDemandValue v = doc.atKey("big");
            assertEquals(JsonType.NUMBER, v.type());
            assertEquals(NumberType.BIG_INTEGER, v.getNumberType());
            assertEquals("123456789012345678901234567890", v.toJsonString());
        }
    }

    // ------------------------------------------------------------------ arrays

    @Test
    void arrayDocumentsPreserveInteriorWhitespace() {
        assertDocument("[]", "[]");
        assertDocument("[ ]", "[ ]");
        assertDocument("[1,2,3]", "[1,2,3]");
        assertDocument("[ 1 , 2 ]", "[ 1 , 2 ]");
        assertDocument("[[1,2],[3],[4,[5]]]", "[[1,2],[3],[4,[5]]]");
        assertDocument("[null,true,false,\"s\",5,5.0]", "[null,true,false,\"s\",5,5.0]");
    }

    @Test
    void arrayValueAndArraySerializer() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":[1,2,3]}");
            OnDemandValue v = doc.atKey("a");
            assertEquals(JsonType.ARRAY, v.type());
            assertEquals("[1,2,3]", v.toJsonString());
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a\":[1,2,3]}");
            OnDemandArray arr = doc.atKey("a").getArray();
            assertEquals("[1,2,3]", arr.toJsonString());
            assertEquals("[1,2,3]", OnDemandSerialization.toJsonString(arr));
        }
    }

    @Test
    void rootArrayViaGetArray() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[ 1, 2 ]");
            assertEquals("[ 1, 2 ]", doc.getArray().toJsonString());
        }
    }

    @Test
    void onDemandArrayIteratorValuesAreRaw() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[ 10, {\"k\": 20} ]");
            List<String> got = new ArrayList<>();
            for (OnDemandValue v : doc.getArray()) {
                got.add(v.toJsonString());
            }
            assertEquals(List.of("10", "{\"k\": 20}"), got);
        }
    }

    // ------------------------------------------------------------------ objects

    @Test
    void objectDocumentsPreserveInteriorWhitespace() {
        assertDocument("{}", "{}");
        assertDocument("{ }", "{ }");
        assertDocument("{\"a\":1}", "{\"a\":1}");
        assertDocument("{ \"a\" : 1 }", "{ \"a\" : 1 }");
        assertDocument("{\"a\":[1,2,{\"b\":true}],\"c\":\"hello\"}",
                "{\"a\":[1,2,{\"b\":true}],\"c\":\"hello\"}");
        assertDocument("{\"escaped\":\"a\\n\\\"b\\\\c\\u00e9\"}",
                "{\"escaped\":\"a\\n\\\"b\\\\c\\u00e9\"}");
    }

    @Test
    void objectValueAndObjectSerializer() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"b\":{\"c\":true},\"a\":1}");
            OnDemandValue v = doc.atKey("b");
            assertEquals(JsonType.OBJECT, v.type());
            assertEquals("{\"c\":true}", v.toJsonString());
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"b\":{\"c\":true},\"a\":1}");
            OnDemandObject obj = doc.atKey("b").getObject();
            assertEquals("{\"c\":true}", obj.toJsonString());
            assertEquals("{\"c\":true}", OnDemandSerialization.toJsonString(obj));
        }
    }

    @Test
    void rootObjectViaGetObject() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{ \"a\" : 1 }");
            assertEquals("{ \"a\" : 1 }", doc.getObject().toJsonString());
        }
    }

    @Test
    void duplicateKeysArePreserved() {
        assertDocument("{\"a\":1,\"a\":2}", "{\"a\":1,\"a\":2}");
    }

    @Test
    void fieldValueSerialization() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"a b\":\"x\\ny\"}");
            OnDemandObject obj = doc.getObject();
            List<String> keys = new ArrayList<>();
            List<String> values = new ArrayList<>();
            for (OnDemandField f : obj) {
                keys.add(f.unescapedKey());
                values.add(f.value().toJsonString());
            }
            assertEquals(List.of("a b"), keys);
            assertEquals(List.of("\"x\\ny\""), values);
        }
    }

    @Test
    void scalarRawJsonIsNonConsuming() {
        // C++ value::raw_json() returns raw_json_token() (a peek) for scalars, unlike the
        // consuming array/object branches, so the value can still be read afterwards.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandValue v = parser.iterate("[1,2,3]").getArray().at(0);
            assertEquals("1", v.rawJson());
            // Still usable: the peek did not consume the value.
            assertEquals(1L, v.getInt64());
        }
    }

    @Test
    void containerRawJsonConsumes() {
        // Array/object raw_json consume the container (mirroring C++ array::raw_json/object::raw_json).
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandValue v = parser.iterate("{\"v\":[1,2]}").atKey("v");
            assertEquals("[1,2]", v.rawJson());
        }
    }

    // ------------------------------------------------------------------ serialization wrappers

    @Test
    void documentWrapperMatchesMethod() {
        String expected;
        try (OnDemandParser parser = new OnDemandParser()) {
            expected = parser.iterate("[1,{\"a\":2}]").toJsonString();
        }
        // toJsonString consumes the document, so each call needs a fresh iteration.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[1,{\"a\":2}]");
            assertEquals(expected, OnDemandSerialization.toJsonString(doc));
        }
    }

    @Test
    void valueWrapperMatchesMethod() {
        String expected;
        try (OnDemandParser parser = new OnDemandParser()) {
            expected = parser.iterate("{\"v\":[1,2]}").atKey("v").toJsonString();
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandValue v = parser.iterate("{\"v\":[1,2]}").atKey("v");
            assertEquals(expected, OnDemandSerialization.toJsonString(v));
        }
    }

    // ------------------------------------------------------------------ round trips

    @Test
    void parseSerializeParseIsStable() {
        List<String> docs = List.of(
                "5", "-42", "9223372036854775807", "18446744073709551615",
                "-9223372036854775808", "3.5", "0.5", "-0.5", "3.0", "1e3", "1e23", "0.1",
                "\"hello\"", "\"\"", "\"a\\n\\\"b\\\\c\"", "\"caf\\u00e9\\u20ac\"",
                "true", "false", "null",
                "[]", "[1,2,3]", "[[1,2],[3],[4,[5]]]",
                "[null,true,false,\"s\",5,5.0]",
                "{}", "{\"a\":1,\"b\":2}",
                "{\"a\":[1,2,{\"b\":true}],\"c\":\"hello\",\"d\":3.5,\"e\":null,\"f\":-42,\"g\":false}",
                "{\"nested\":{\"deep\":{\"deeper\":[1,2,3]}}}",
                "{\"escaped\":\"a\\n\\\"b\\\\c\\u00e9\"}",
                "{\"whole\":3.0,\"half\":0.5,\"neg\":-0.5}",
                "{\"u\":18446744073709551615,\"i\":9223372036854775807}",
                "{\"big\":123456789012345678901234567890}",
                "{\"dup\":1,\"dup\":2}"
        );
        for (String json : docs) {
            String text;
            try (OnDemandParser parser = new OnDemandParser()) {
                text = parser.iterate(json).toJsonString();
            }
            String firstCanonical;
            try (OnDemandParser parser = new OnDemandParser()) {
                firstCanonical = canonical(parser.iterate(json));
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                // Re-serializing the reparsed document must be textually identical.
                assertEquals(text, parser.iterate(text).toJsonString(),
                        "raw serialize->parse->serialize drift for " + json);
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                assertEquals(firstCanonical, canonical(parser.iterate(text)),
                        "canonical tree changed after round-trip for " + json);
            }
        }
    }

    @Test
    void serializedValueReparsesToSameCanonicalForm() {
        String json = "{\"obj\":{\"x\":[1,2],\"y\":\"s\"},\"n\":3.5}";
        String valueText;
        try (OnDemandParser parser = new OnDemandParser()) {
            valueText = parser.iterate(json).atKey("obj").toJsonString();
        }
        String valueCanonical;
        try (OnDemandParser parser = new OnDemandParser()) {
            valueCanonical = canonicalValue(parser.iterate(json).atKey("obj"));
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(valueCanonical, canonical(parser.iterate(valueText)),
                    "value serialization did not round-trip");
        }
    }

    @Test
    void invalidValueAndDocumentThrow() {
        assertThrows(IllegalStateException.class, () -> OnDemandValue.invalid().toJsonString());
        assertThrows(IllegalStateException.class, () -> new OnDemandDocument().toJsonString());
    }

    // ------------------------------------------------------------------ helpers

    private static void assertDocument(String json, String expected) {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(json);
            assertEquals(expected, doc.toJsonString(), "document serialization of " + json);
        }
    }

    /** Canonicalize a whole document (mirrors the CrossValidationDomOnDemandTest style). */
    private static String canonical(OnDemandDocument doc) {
        return switch (doc.type()) {
            case OBJECT -> canonicalObject(doc.getObject());
            case ARRAY -> canonicalArray(doc.getArray());
            case STRING -> "\"" + escape(doc.getString()) + "\"";
            case NUMBER -> doc.getNumberType() == NumberType.BIG_INTEGER
                    ? doc.getRawJsonString().toString()
                    : canonicalNumber(doc.getNumber());
            case BOOLEAN -> Boolean.toString(doc.getBool());
            case NULL -> "null";
            default -> throw new IllegalStateException("Unexpected root type " + doc.type());
        };
    }

    private static String canonicalValue(OnDemandValue v) {
        return switch (v.type()) {
            case OBJECT -> canonicalObject(v.getObject());
            case ARRAY -> canonicalArray(v.getArray());
            case STRING -> "\"" + escape(v.getString()) + "\"";
            case NUMBER -> canonicalNumberValue(v);
            case BOOLEAN -> Boolean.toString(v.getBool());
            case NULL -> "null";
            default -> throw new IllegalStateException("Unexpected value type " + v.type());
        };
    }

    /**
     * Canonicalize a number value. A big integer cannot be materialised by {@code getNumber()}
     * (it throws {@code BIGINT_ERROR}), so it is taken from the raw token instead.
     */
    private static String canonicalNumberValue(OnDemandValue v) {
        if (v.getNumberType() == NumberType.BIG_INTEGER) {
            return v.rawJsonToken().trim();
        }
        return canonicalNumber(v.getNumber());
    }

    private static String canonicalObject(OnDemandObject obj) {
        List<String> fields = new ArrayList<>();
        for (OnDemandField field : obj) {
            fields.add("\"" + escape(field.unescapedKey()) + "\":" + canonicalValue(field.value()));
        }
        return "{" + String.join(",", fields) + "}";
    }

    private static String canonicalArray(OnDemandArray arr) {
        List<String> items = new ArrayList<>();
        for (OnDemandValue e : arr) {
            items.add(canonicalValue(e));
        }
        return "[" + String.join(",", items) + "]";
    }

    private static String canonicalNumber(OnDemandNumber n) {
        return switch (n.getNumberType()) {
            case SIGNED_INTEGER -> Long.toString(n.getInt64());
            case UNSIGNED_INTEGER -> Long.toUnsignedString(n.getUint64());
            case FLOATING_POINT_NUMBER -> Double.toString(n.getDouble());
            case BIG_INTEGER -> throw new IllegalStateException(
                    "big integer cannot be materialised by OnDemandNumber");
        };
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}