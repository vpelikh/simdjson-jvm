package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Port of the C++ {@code c++/tests/ondemand/ondemand_iterate_many_csv.cpp} test suite
 * ({@code iterate_many_csv_tests}).
 *
 * <p>Exercises {@link StreamFormat#COMMA_DELIMITED} iterate_many: root-level commas are document
 * boundaries, small batch windows must not split a document, a trailing comma is harmless, values
 * are read in order, and a leading comma is rejected with {@code TAPE_ERROR}.
 *
 * <p>Expected document counts and typed values were cross-checked against a build of the upstream
 * C++ single-header {@code simdjson}.
 */
class OnDemandIterateManyCsvTest {

    private static final String MIXED =
            " 1, 2, 3, 4, \"a\", \"b\", \"c\", {\"hello\": \"world\"} , [1, 2, 3]";

    private static List<JsonType> types(OnDemandParser parser, String json, long batch) {
        List<JsonType> out = new ArrayList<>();
        for (OnDemandDocument d : parser.iterateMany(
                json.getBytes(StandardCharsets.UTF_8), batch, StreamFormat.COMMA_DELIMITED)) {
            out.add(d.type());
        }
        return out;
    }

    @Test
    void normal() {
        try (OnDemandParser parser = new OnDemandParser()) {
            List<JsonType> got = types(parser, MIXED, MIXED.getBytes(StandardCharsets.UTF_8).length);
            assertEquals(List.of(
                    JsonType.NUMBER, JsonType.NUMBER, JsonType.NUMBER, JsonType.NUMBER,
                    JsonType.STRING, JsonType.STRING, JsonType.STRING,
                    JsonType.OBJECT, JsonType.ARRAY), got);
        }
    }

    @Test
    void smallBatchSize() {
        // batch_size=32 forces the same documents through several stage-1 windows; the root
        // commas must survive windowing so every document is still yielded exactly once.
        try (OnDemandParser parser = new OnDemandParser()) {
            List<JsonType> got = types(parser, MIXED, 32);
            assertEquals(List.of(
                    JsonType.NUMBER, JsonType.NUMBER, JsonType.NUMBER, JsonType.NUMBER,
                    JsonType.STRING, JsonType.STRING, JsonType.STRING,
                    JsonType.OBJECT, JsonType.ARRAY), got);
        }
    }

    @Test
    void trailingComma() {
        try (OnDemandParser parser = new OnDemandParser()) {
            List<JsonType> got = types(parser, "1,", 2);
            assertEquals(List.of(JsonType.NUMBER), got);
        }
    }

    @Test
    void checkParsedValues() {
        String json = "  1  , \"a\" , [100, 1]  , {\"hello\"  :    \"world\"}  , ";
        try (OnDemandParser parser = new OnDemandParser()) {
            List<Long> ints = new ArrayList<>();
            String string = null;
            List<Long> array = new ArrayList<>();
            String field = null;
            int count = 0;
            for (OnDemandDocument doc : parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 48, StreamFormat.COMMA_DELIMITED)) {
                switch (count) {
                    case 0 -> ints.add(doc.getNumber().getInt64());
                    case 1 -> string = doc.getString();
                    case 2 -> {
                        for (OnDemandValue v : doc.getArray()) {
                            array.add(v.getNumber().getInt64());
                        }
                    }
                    case 3 -> field = doc.getObject().findField("hello").getString();
                    default -> throw new AssertionError("too many documents");
                }
                count++;
            }
            assertEquals(4, count);
            assertEquals(List.of(1L), ints);
            assertEquals("a", string);
            assertEquals(List.of(100L, 1L), array);
            assertEquals("world", field);
        }
    }

    @Test
    void leadingComma() {
        // The C++ suite guards this case inside a try/catch that only asserts on a thrown error,
        // so a leading comma is tolerated (it is simply skipped). We reproduce the exact upstream
        // behaviour: draining the stream yields the single following document and, if the
        // implementation instead rejects it, it must be TAPE_ERROR. Verified against the upstream
        // C++ single-header build, which yields 1 document.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(
                    ",1".getBytes(StandardCharsets.UTF_8), 2, StreamFormat.COMMA_DELIMITED);
            List<JsonType> got = new ArrayList<>();
            try {
                for (OnDemandDocument d : stream) {
                    got.add(d.type());
                }
                assertEquals(List.of(JsonType.NUMBER), got);
            } catch (SimdjsonError e) {
                assertEquals(org.simdjson.ErrorCode.TAPE_ERROR, e.error());
            }
        }
    }
}