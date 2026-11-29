package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the DOM document stream (issue #11): {@link DomDocumentStream} for NDJSON,
 * RFC 7464 (RS-delimited), comma-delimited and newline-delimited formats.
 */
class DomDocumentStreamTest {

    private static List<Long> rootInt64s(DomDocumentStream stream) {
        List<Long> result = new ArrayList<>();
        for (DomElement doc : stream) {
            result.add(doc.getInt64());
        }
        return result;
    }

    // ------------------------------------------------------------------ NDJSON / whitespace

    @Test
    void parsesNewlineDelimitedIntegers() {
        try (DomParser parser = new DomParser()) {
            String json = "1\n2\n3\n4\n5\n";
            List<Long> got = rootInt64s(parser.parseMany(json.getBytes(StandardCharsets.UTF_8)));
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L), got);
        }
    }

    @Test
    void parsesWhitespaceDelimitedObjects() {
        try (DomParser parser = new DomParser()) {
            String json = "{\"a\":1} {\"a\":2} {\"a\":3}";
            List<Long> got = new ArrayList<>();
            for (DomElement doc : parser.parseMany(json.getBytes(StandardCharsets.UTF_8))) {
                got.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void singleDocument() {
        try (DomParser parser = new DomParser()) {
            assertEquals(List.of(7L), rootInt64s(parser.parseMany(new byte[]{'7'})));
        }
    }

    @Test
    void emptyInputYieldsNoDocuments() {
        try (DomParser parser = new DomParser()) {
            assertEquals(List.of(), rootInt64s(parser.parseMany(new byte[0])));
        }
    }

    @Test
    void iteratesAcrossBatchBoundaries() {
        try (DomParser parser = new DomParser()) {
            // Self-delimiting object documents (each `{"i":N}`) force a document to span the
            // batch boundary. Scalar-number windows can legally split a number into two JSON
            // documents (e.g. `67` -> `6` + `7`), so use containers instead.
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 100; i++) {
                sb.append("{\"i\":").append(i).append("}\n");
            }
            List<Long> got = new ArrayList<>();
            for (DomElement doc : parser.parseMany(sb.toString().getBytes(StandardCharsets.UTF_8), 64)) {
                got.add(doc.atKey("i").getInt64());
            }
            List<Long> expected = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                expected.add((long) i);
            }
            assertEquals(expected, got);
        }
    }

    @Test
    void sizeInBytesReflectsInput() {
        try (DomParser parser = new DomParser()) {
            byte[] bytes = "1\n2\n".getBytes(StandardCharsets.UTF_8);
            assertEquals(4, parser.parseMany(bytes).sizeInBytes());
        }
    }

    @Test
    void forEachStyleIteration() {
        try (DomParser parser = new DomParser()) {
            String json = "10\n20\n30\n";
            int count = 0;
            long sum = 0;
            for (DomElement doc : parser.parseMany(json.getBytes(StandardCharsets.UTF_8))) {
                count++;
                sum += doc.getInt64();
            }
            assertEquals(3, count);
            assertEquals(60L, sum);
        }
    }

    // ------------------------------------------------------------------ newline_delimited

    @Test
    void newlineDelimitedFormat() {
        try (DomParser parser = new DomParser()) {
            String json = "{\"x\":1}\n{\"x\":2}\n{\"x\":3}\n";
            List<Long> got = new ArrayList<>();
            for (DomElement doc : parser.parseMany(
                    json.getBytes(StandardCharsets.UTF_8), 100, StreamFormat.NEWLINE_DELIMITED)) {
                got.add(doc.atKey("x").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    // ------------------------------------------------------------------ json_sequence (RFC 7464)

    @Test
    void jsonSequenceObjects() {
        try (DomParser parser = new DomParser()) {
            byte[] json = new byte[]{
                    0x1E, '{', '}', 0x1E, '{', '"', 'a', '"', ':', '1', '}', 0x1E, '[', '1', ']'
            };
            assertEquals(List.of(ElementType.OBJECT.name(), ElementType.OBJECT.name(),
                            ElementType.ARRAY.name()),
                    rootTypes(parser.parseMany(json, 100, StreamFormat.JSON_SEQUENCE)));
        }
    }

    private static List<String> rootTypes(DomDocumentStream stream) {
        List<String> result = new ArrayList<>();
        for (DomElement doc : stream) {
            result.add(doc.type().name());
        }
        return result;
    }

    // ------------------------------------------------------------------ comma_delimited

    @Test
    void commaDelimited() {
        try (DomParser parser = new DomParser()) {
            String json = "{\"a\":1},{\"a\":2},{\"a\":3}";
            List<Long> got = new ArrayList<>();
            for (DomElement doc : parser.parseMany(
                    json.getBytes(StandardCharsets.UTF_8), 100, StreamFormat.COMMA_DELIMITED)) {
                got.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void sourceScalarBeforeTruncated() {
        try (DomParser parser = new DomParser()) {
            // A scalar followed by a truncated document: source() must stop at the end of
            // the scalar, so that currentIndex() + source().length() is its end (C++
            // document_stream::iterator::source, upstream mirror of source_scalar_before_truncated).
            String json = "{\"id\":1},12,\"a,\\\"b\",{\"id\":2,\"s\":\"trunc)";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            List<String> got = new ArrayList<>();
            DomDocumentStream stream = parser.parseMany(bytes, bytes.length, StreamFormat.COMMA_DELIMITED);
            for (DomElement doc : stream) {
                got.add(stream.source());
            }
            assertEquals(List.of("{\"id\":1}", "12", "\"a,\\\"b\""), got);
        }
    }

    @Test
    void commaDelimitedArray() {
        try (DomParser parser = new DomParser()) {
            String json = "[{\"a\":1},{\"a\":2},{\"a\":3}]";
            List<Long> got = new ArrayList<>();
            for (DomElement doc : parser.parseMany(
                    json.getBytes(StandardCharsets.UTF_8), 100, StreamFormat.COMMA_DELIMITED_ARRAY)) {
                got.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    // ------------------------------------------------------------------ misc

    @Test
    void iteratorRunsOutWithNoSuchElement() {
        try (DomParser parser = new DomParser();
             DomDocumentStream stream = parser.parseMany(new byte[]{'1'})) {
            java.util.Iterator<DomElement> it = stream.iterator();
            assertTrue(it.hasNext());
            DomElement first = it.next();
            assertEquals(1L, first.getInt64());
            assertThrows(NoSuchElementException.class, it::next);
        }
    }

    @Test
    void streamIsAutoCloseable() {
        // `new byte[]{'1'}` has no spare padding, so parseMany(byte[]) owns a padded native
        // copy; closing the stream must release it (this completes cleanly via try-with-resources).
        try (DomParser parser = new DomParser();
             DomDocumentStream stream = parser.parseMany(new byte[]{'1'})) {
            assertEquals(1, stream.sizeInBytes());
            for (DomElement d : stream) {
                assertEquals(1L, d.getInt64());
            }
        }
    }

    /**
     * Mirror of the C++ {@code parse_many_number_as_string} (document_stream_tests.cpp):
     * {@code parseMany()} must honor {@link DomParser#numberAsString(boolean)} even on a
     * parser that never ran {@code parse()}. Without the fix the big integers fail to store
     * as strings and the array/root-scalar documents error out instead of yielding 3.
     */
    @Test
    void parseManyHonoursNumberAsString() {
        String input = "[123456789012345678901234]\n{\"b\": 1}\n123456789012345678901234\n";
        try (DomParser parser = new DomParser()) {
            parser.numberAsString(true);
            int count = 0;
            for (DomElement doc : parser.parseMany(input.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                doc.type();
                count++;
            }
            assertEquals(3, count);
        }
    }

    /**
     * Mirror of the C++ {@code root_numbers_in_stream} (document_stream_tests.cpp): documents
     * that are bare numbers, including one at the very end of the input, round-trip through
     * the DOM serializer exactly as C++ prints them.
     */
    @Test
    void rootNumbersInStream() {
        String input = "1\n2.5\n-3e2 [4]\n\t17";
        StringBuilder got = new StringBuilder();
        try (DomParser parser = new DomParser()) {
            for (DomElement doc : parser.parseMany(input.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                got.append(doc.toJsonString()).append('|');
            }
        }
        assertEquals("1|2.5|-300.0|[4]|17|", got.toString());
    }

    /**
     * Mirror of the C++ {@code complete_value_before_next_batch_punctuation}
     * (document_stream_tests.cpp): the structural index one past the last token of a partial
     * batch is the end of this window, and the byte there belongs to the next window. A
     * finished document must not be deferred because that byte is ',', ':', ']' or '}'; a
     * document that itself ends with '{', '[', ',' or ':' still goes to the next batch (#2963).
     */
    @Test
    void completeValueBeforeNextBatchPunctuation() {
        StringBuilder object = new StringBuilder("{\"k\":\"abcdefghijklmno\"}");
        while (object.length() < 32) {
            object.append(' ');
        }
        object.append(",{\"z\":2}");
        try (DomParser parser = new DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(
                    object.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), 32);
            java.util.Iterator<DomElement> it = stream.iterator();
            assertTrue(it.hasNext(), "object input yields the completed first document");
            assertEquals("abcdefghijklmno", it.next().atKey("k").getString());
        }
        StringBuilder number = new StringBuilder("123");
        while (number.length() < 32) {
            number.append(' ');
        }
        number.append("]");
        try (DomParser parser = new DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(
                    number.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), 32);
            java.util.Iterator<DomElement> it = stream.iterator();
            assertTrue(it.hasNext(), "number input yields the completed first document");
            assertEquals(123L, it.next().getInt64());
        }
    }

    /**
     * Mirror of the C++ {@code white_space_before_string_cut_by_batch}
     * (document_stream_tests.cpp): with batch size 32 the second batch starts with white
     * space and cuts a 26-byte string. A string that fits in a batch starting at its
     * quote must not surface as CAPACITY; stage 1 resumes at the quote instead (#3095).
     */
    @Test
    void whiteSpaceBeforeStringCutByBatch() {
        byte[] json = ("\"a\"" + " ".repeat(40) + "\"" + "x".repeat(24) + "\" \"b\"")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int[] expectedIndex = {0, 43, 70};
        String[] expectedValue = {"a", "x".repeat(24), "b"};
        try (DomParser parser = new DomParser()) {
            org.simdjson.dom.DomDocumentStream stream =
                    parser.parseMany(json, 32, StreamFormat.WHITESPACE_DELIMITED);
            java.util.List<Integer> indexes = new ArrayList<>();
            java.util.List<String> values = new ArrayList<>();
            int count = 0;
            for (DomElement doc : stream) {
                assertTrue(count < expectedValue.length, "input overflow");
                indexes.add(stream.currentIndex());
                values.add(doc.getString());
                count++;
            }
            assertEquals(3, count, "document count");
            for (int i = 0; i < expectedValue.length; i++) {
                assertEquals(expectedValue[i], values.get(i), "value " + i);
                assertEquals(expectedIndex[i], (int) indexes.get(i), "index " + i);
            }
        }
    }

    /**
     * Mirror of the C++ {@code white_space_before_document_cut_by_comma_delimited_batch}
     * (document_stream_tests.cpp): a comma-delimited batch that holds only white space
     * and the start of a cut document, with no root comma, resumes at the document
     * rather than reporting a too-big record (#3095). Checked for a cut string and a
     * cut array.
     */
    @Test
    void whiteSpaceBeforeDocumentCutByCommaDelimitedBatch() {
        String quoted = "\"" + "x".repeat(24) + "\"";
        String[] cut = {quoted, "[1,2,3,4,5,6,7,8,9,10,11]"};
        for (String doc0 : cut) {
            byte[] json = ("\"a\"," + " ".repeat(40) + doc0 + ", \"b\"")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (DomParser parser = new DomParser()) {
                org.simdjson.dom.DomDocumentStream stream =
                        parser.parseMany(json, 32, StreamFormat.COMMA_DELIMITED);
                int count = 0;
                for (DomElement doc : stream) {
                    assertTrue(count < 3, "input: " + doc0);
                    if (count == 1) {
                        assertEquals(44, stream.currentIndex(),
                                "second document index for " + doc0);
                        assertEquals(doc0, doc.toJsonString(),
                                "second document value for " + doc0);
                    }
                    count++;
                }
                assertEquals(3, count, "documents for " + doc0);
            }
        }
    }
}