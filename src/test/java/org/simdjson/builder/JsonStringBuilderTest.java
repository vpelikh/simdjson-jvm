package org.simdjson.builder;

import org.junit.jupiter.api.Test;
import org.simdjson.dom.DomParser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Exercises {@link JsonStringBuilder}: escaping, number formatting, container
 * punctuation and key/value appends.
 */
class JsonStringBuilderTest {

    @Test
    void appendsBooleansAndNumbers() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.append(true);
        b.appendComma();
        b.append(false);
        b.appendComma();
        b.append(42L);
        b.appendComma();
        b.append(3.5);
        assertEquals("true,false,42,3.5", b.toString());
    }

    @Test
    void appendsUint64() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.appendUint64(-1L); // 2^64-1
        assertEquals("18446744073709551615", b.toString());
    }

    @Test
    void appendsNullAndRaw() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.appendNull();
        b.appendRaw("{\"a\":1}");
        assertEquals("null{\"a\":1}", b.toString());
    }

    @Test
    void escapesStringsWithQuotes() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.escapeAndAppendWithQuotes("he\"llo\\world");
        assertEquals("\"he\\\"llo\\\\world\"", b.toString());
    }

    @Test
    void escapesControlCharacters() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.escapeAndAppendWithQuotes("a\nb\tc\u0000");
        assertEquals("\"a\\nb\\tc\\u0000\"", b.toString());
    }

    @Test
    void escapeAndAppendDoesNotQuote() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.escapeAndAppend("x\"y");
        assertEquals("x\\\"y", b.toString());
    }

    @Test
    void escapeAndAppendWithQuotesChar() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.escapeAndAppendWithQuotes('"');
        assertEquals("\"\\\"\"", b.toString());
    }

    @Test
    void containerPunctuation() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.startObject();
        b.appendKeyValue("a", 1L);
        b.appendComma();
        b.appendKeyValue("b", "x");
        b.endObject();
        assertEquals("{\"a\":1,\"b\":\"x\"}", b.toString());
    }

    @Test
    void startEndArrays() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.startArray();
        b.append(1L);
        b.appendComma();
        b.append(2L);
        b.endArray();
        assertEquals("[1,2]", b.toString());
    }

    @Test
    void appendKeyValueBooleanAndNull() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.startObject();
        b.appendKeyValue("flag", true);
        b.appendComma();
        b.appendKeyValueNull("nil");
        b.endObject();
        assertEquals("{\"flag\":true,\"nil\":null}", b.toString());
    }

    @Test
    void clearResetsContent() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.append(1L);
        assertEquals(1, b.size());
        b.clear();
        assertEquals(0, b.size());
        assertEquals("", b.toString());
    }

    @Test
    void validateStructureBalanced() {
        JsonStringBuilder b = new JsonStringBuilder();
        b.startObject();
        b.appendKeyValue("a", 1L);
        b.endObject();
        assertEquals(true, b.validateStructure());
    }

    // Without SIMDJSON_ENABLE_NAN_INF (the default build), JSON has no NaN or
    // Infinity: the builder writes null, as JSON.stringify does.
    // Mirrors C++ nan_inf_as_null.
    @Test
    void nanAndInfinityAreWrittenAsNull() {
        JsonStringBuilder sb = new JsonStringBuilder();
        sb.startArray();
        sb.append(1.5);
        sb.appendComma();
        sb.append(Double.NaN);
        sb.appendComma();
        sb.append(Double.POSITIVE_INFINITY);
        sb.appendComma();
        sb.append(Double.NEGATIVE_INFINITY);
        sb.appendComma();
        sb.append((double) Float.NaN);
        sb.appendComma();
        sb.append((double) Float.NEGATIVE_INFINITY);
        sb.endArray();
        assertEquals("[1.5,null,null,null,null,null]", sb.toString());

        // The result is valid JSON again.
        try (DomParser parser = new DomParser()) {
            assertNotNull(parser.parse(sb.toString()));
        }
    }

    // A non-finite double under a key follows the same policy.
    @Test
    void keyValueDoubleNonFiniteWritesNull() {
        JsonStringBuilder sb = new JsonStringBuilder();
        sb.startObject();
        sb.appendKeyValue("x", Double.POSITIVE_INFINITY);
        sb.endObject();
        assertEquals("{\"x\":null}", sb.toString());
    }
}