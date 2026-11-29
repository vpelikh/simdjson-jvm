package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the on-demand document stream (issue #11): {@link OnDemandDocumentStream} for
 * NDJSON, RFC 7464 (RS-delimited), comma-delimited and newline-delimited formats.
 */
class OnDemandDocumentStreamTest {

    private static List<Long> ints(OnDemandDocumentStream stream) {
        List<Long> result = new ArrayList<>();
        for (OnDemandDocument doc : stream) {
            result.add(doc.getInt64());
        }
        return result;
    }

    private static List<String> strings(OnDemandDocumentStream stream) {
        List<String> result = new ArrayList<>();
        for (OnDemandDocument doc : stream) {
            result.add(doc.getString());
        }
        return result;
    }

    // ------------------------------------------------------------------ NDJSON / whitespace

    @Test
    void parsesNewlineDelimitedIntegers() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "1\n2\n3\n4\n5\n";
            List<Long> got = ints(parser.iterateMany(json.getBytes(StandardCharsets.UTF_8)));
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L), got);
        }
    }

    @Test
    void parsesWhitespaceDelimitedObjects() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"a\":1} {\"a\":2} {\"a\":3}";
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(json.getBytes(StandardCharsets.UTF_8))) {
                got.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void singleDocument() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(List.of(7L), ints(parser.iterateMany(new byte[]{'7'})));
        }
    }

    @Test
    void emptyInputYieldsNoDocuments() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(List.of(), ints(parser.iterateMany(new byte[0])));
        }
    }

    @Test
    void iteratesAcrossBatchBoundaries() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Self-delimiting object documents (each `{"i":N}`) force a document to span the
            // batch boundary. Scalar-number windows can legally split a number into two JSON
            // documents (e.g. `67` -> `6` + `7`), so use containers instead.
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 100; i++) {
                sb.append("{\"i\":").append(i).append("}\n");
            }
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(sb.toString().getBytes(StandardCharsets.UTF_8), 64)) {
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
        try (OnDemandParser parser = new OnDemandParser()) {
            byte[] bytes = "1\n2\n".getBytes(StandardCharsets.UTF_8);
            assertEquals(4, parser.iterateMany(bytes).sizeInBytes());
        }
    }

    @Test
    void forEachStyleIteration() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "10\n20\n30\n";
            int count = 0;
            long sum = 0;
            for (OnDemandDocument doc : parser.iterateMany(json.getBytes(StandardCharsets.UTF_8))) {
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
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"x\":1}\n{\"x\":2}\n{\"x\":3}\n";
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 100, StreamFormat.NEWLINE_DELIMITED)) {
                got.add(doc.atKey("x").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    // ------------------------------------------------------------------ json_sequence (RFC 7464)

    @Test
    void jsonSequenceObjects() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // RS (0x1E) delimiters with a leading RS per RFC 7464.
            byte[] json = new byte[]{
                    0x1E, '{', '}', 0x1E, '{', '"', 'a', '"', ':', '1', '}', 0x1E, '[', '1', ']'
            };
            List<String> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(json, 100, StreamFormat.JSON_SEQUENCE)) {
                got.add(doc.type().name());
            }
            assertEquals(List.of("OBJECT", "OBJECT", "ARRAY"), got);
        }
    }

    @Test
    void jsonSequenceScalars() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // RS-delimited scalar documents, each followed by a newline (RFC 7464 practice).
            // A scalar must be followed by whitespace so the number parser recognizes its end.
            byte[] json = new byte[]{
                    0x1E, '1', '\n', 0x1E, '"', 'h', 'i', '"', '\n', 0x1E, 't', 'r', 'u', 'e', '\n'
            };
            List<Object> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(json, 100, StreamFormat.JSON_SEQUENCE)) {
                switch (doc.type()) {
                    case NUMBER:
                        got.add(doc.getInt64());
                        break;
                    case STRING:
                        got.add(doc.getString());
                        break;
                    case BOOLEAN:
                        got.add(doc.getBool());
                        break;
                    default:
                        got.add(doc.type());
                }
            }
            assertEquals(List.of(1L, "hi", true), got);
        }
    }

    // ------------------------------------------------------------------ comma_delimited

    @Test
    void commaDelimited() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "{\"a\":1},{\"a\":2},{\"a\":3}";
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 100, StreamFormat.COMMA_DELIMITED)) {
                got.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void commaDelimitedArray() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "[{\"a\":1},{\"a\":2},{\"a\":3}]";
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 100, StreamFormat.COMMA_DELIMITED_ARRAY)) {
                got.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    @Test
    void commaDelimitedWithNestedCommas() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "[1,[2,3]],{\"a\":4}";
            List<String> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 100, StreamFormat.COMMA_DELIMITED)) {
                got.add(doc.type().name());
            }
            assertEquals(List.of("ARRAY", "OBJECT"), got);
        }
    }

    // ------------------------------------------------------------------ source() ranges

    @Test
    void sourceAfterPartialRead() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // source() must not depend on how much of the document was consumed, so that
            // currentIndex() + source().length() gives the end of the document (C++
            // document_stream::iterator::source always walks from the root).
            String json = "{\"id\":0,\"a\":[1,{\"k\":\",]}\"}]},{\"id\":1,\"a\":[2]},12,{\"id\":2,\"s\":\"trunc)";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            List<String> expected = List.of("{\"id\":0,\"a\":[1,{\"k\":\",]}\"}]}", "{\"id\":1,\"a\":[2]}", "12");
            OnDemandDocumentStream stream = parser.iterateMany(bytes, bytes.length, StreamFormat.COMMA_DELIMITED);
            int counter = 0;
            int endOfLast = 0;
            for (OnDemandDocument doc : stream) {
                assertTrue(counter < 3);
                if (counter < 2) {
                    assertEquals(counter, doc.atKey("id").getInt64());
                } else {
                    assertEquals(12L, doc.getInt64());
                }
                assertEquals(expected.get(counter), stream.source());
                endOfLast = stream.currentIndex() + stream.source().length();
                counter++;
            }
            assertEquals(3, counter);
            assertEquals(json.indexOf(",{\"id\":2"), endOfLast);
        }
    }

    @Test
    void sourceOnCapacityError() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // source() must not crash when the stream is in an error state: it returns the
            // rest of the input, as the DOM document_stream does.
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < 100; i++) {
                sb.append("{\"a\":\"xxxxxxxxxxxxxxxxxxxx\"},");
            }
            String json = sb.toString();
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            OnDemandDocumentStream stream = parser.iterateMany(bytes, 1024, StreamFormat.COMMA_DELIMITED);
            SimdjsonError err = assertThrows(SimdjsonError.class, () -> stream.iterator().hasNext());
            assertEquals(ErrorCode.CAPACITY, err.error());
            assertEquals(json, stream.source());
        }
    }

    @Test
    void stringDocumentWithColonInPadding() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // The padding may contain anything: a ':' right after the last string document
            // must not be mistaken for the separator of a key (json_iterator::skip_child
            // checks at_end() before peeking past the closing quote).
            String[] inputs = {"\"abc\",{\"id\"", "\"abc\" {\"id\"", "\"abc\""};
            for (String input : inputs) {
                byte[] raw = input.getBytes(StandardCharsets.UTF_8);
                byte[] buffer = new byte[raw.length + org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING];
                java.util.Arrays.fill(buffer, (byte) ':');
                System.arraycopy(raw, 0, buffer, 0, raw.length);
                org.simdjson.PaddedStringView view = new org.simdjson.PaddedStringView(
                        java.lang.foreign.MemorySegment.ofArray(buffer), raw.length, buffer.length);
                StreamFormat format = input.indexOf(',') >= 0
                        ? StreamFormat.COMMA_DELIMITED : StreamFormat.WHITESPACE_DELIMITED;
                List<String> got = new ArrayList<>();
                OnDemandDocumentStream stream = parser.iterateMany(view, 1 << 20, format);
                for (OnDemandDocument doc : stream) {
                    got.add(stream.source());
                }
                assertEquals(List.of("\"abc\""), got, "input: " + input);
            }
        }
    }

    /**
     * Mirror of the C++ {@code source_of_unclosed_last_document}
     * (ondemand_document_stream_tests.cpp): an invalid last document that is never closed
     * ("[1 2") must not have its {@code source()} run past the end of the input, whatever the
     * padding holds. The structural index at {@code n_structural_indexes} is the end of the
     * batch, not a token to be read as a closing bracket.
     */
    @Test
    void sourceOfUnclosedLastDocument() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String input = "[1] [1 2";
            byte[] raw = input.getBytes(StandardCharsets.UTF_8);
            for (char pad : new char[]{'\0', ']'}) {
                byte[] buffer = java.util.Arrays.copyOf(raw, raw.length
                        + org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING);
                java.util.Arrays.fill(buffer, raw.length, buffer.length, (byte) pad);
                org.simdjson.PaddedStringView view = new org.simdjson.PaddedStringView(
                        java.lang.foreign.MemorySegment.ofArray(buffer), raw.length, buffer.length);
                OnDemandDocumentStream stream = parser.iterateMany(view, 1 << 20,
                        StreamFormat.WHITESPACE_DELIMITED);
                java.util.Iterator<OnDemandDocument> it = stream.iterator();
                assertTrue(it.hasNext(), "pad=" + (int) pad);
                it.next();
                assertEquals("[1]", stream.source(), "pad=" + (int) pad);
                assertTrue(it.hasNext(), "pad=" + (int) pad);
                it.next();
                assertEquals("[1 2", stream.source(), "pad=" + (int) pad);
                assertTrue(stream.currentIndex() + stream.source().length() <= raw.length,
                        "pad=" + (int) pad);
            }
        }
    }

    /**
     * Mirror of the C++ {@code raw_json_of_scalar_documents}
     * (ondemand_document_stream_tests.cpp): document::consume() steps over a scalar root but
     * must leave depth at 0 (as skip_child() does), or document_stream::next_document takes the
     * next document as the rest of this one — and must not advance again when the scalar was
     * already consumed by a getter such as {@code getInt64()}.
     */
    @Test
    void rawJsonOfScalarDocuments() {
        try (OnDemandParser parser = new OnDemandParser()) {
            byte[] json = "1 \"a\" true [2] null {\"b\":3} 4".getBytes(StandardCharsets.UTF_8);
            List<String> expected = List.of("1", "\"a\"", "true", "[2]", "null", "{\"b\":3}", "4");
            List<String> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(json)) {
                got.add(doc.toJsonString()); // calls raw_json()
            }
            assertEquals(expected, got);
            // Same after the scalar has already been read.
            long total = 0;
            int count = 0;
            for (OnDemandDocument doc : parser.iterateMany("5 6 7".getBytes(StandardCharsets.UTF_8))) {
                long v = doc.getInt64();
                assertEquals(String.valueOf(v), doc.toJsonString());
                total += v;
                count++;
            }
            assertEquals(3, count);
            assertEquals(18L, total);
        }
    }

    /**
     * Mirror of the C++ {@code raw_json_ends_on_the_document}
     * (ondemand_document_stream_tests.cpp): raw_json() on each document of a stream ends on the
     * last byte of that document — it includes neither the white space or separator that follows
     * it nor, when a truncated document follows, that document.
     */
    @Test
    void rawJsonEndsOnTheDocument() {
        Object[][] cases = {
            {StreamFormat.WHITESPACE_DELIMITED, "true [1] false {\"a\":1}  \"s\" \n",
                List.of("true", "[1]", "false", "{\"a\":1}", "\"s\""), 0L},
            {StreamFormat.WHITESPACE_DELIMITED, "1\n[2]\n{\"b\":3}\n\"x y\"\n",
                List.of("1", "[2]", "{\"b\":3}", "\"x y\""), 0L},
            {StreamFormat.WHITESPACE_DELIMITED, "1[2]\"s\"{\"k\":1}\"a\\\"b\" \"c\\\\\" -1.5e3",
                List.of("1", "[2]", "\"s\"", "{\"k\":1}", "\"a\\\"b\"", "\"c\\\\\"", "-1.5e3"), 0L},
            {StreamFormat.WHITESPACE_DELIMITED, "1 \"a b\" [2,", List.of("1", "\"a b\""), 3L},
            {StreamFormat.WHITESPACE_DELIMITED, "[1]  [2,", List.of("[1]"), 3L},
            {StreamFormat.COMMA_DELIMITED, "1, [2] , {\"c\":3},\"q\" ,4",
                List.of("1", "[2]", "{\"c\":3}", "\"q\"", "4"), 0L},
            {StreamFormat.COMMA_DELIMITED, "1, \"a\", [2,", List.of("1", "\"a\""), 3L},
            {StreamFormat.JSON_SEQUENCE, "\u001e1\n\u001e[2]\n\u001e\"s\"\n\u001e{\"d\":4}\n",
                List.of("1", "[2]", "\"s\"", "{\"d\":4}"), 0L},
        };
        try (OnDemandParser parser = new OnDemandParser()) {
            for (Object[] c : cases) {
                StreamFormat format = (StreamFormat) c[0];
                byte[] json = ((String) c[1]).getBytes(StandardCharsets.UTF_8);
                List<String> got = new ArrayList<>();
                OnDemandDocumentStream stream = parser.iterateMany(json, 1_000_000L, format);
                for (OnDemandDocument doc : stream) {
                    got.add(doc.rawJson());
                }
                assertEquals(c[2], got, "input: " + c[1]);
                assertEquals(c[3], stream.truncatedBytes(), "truncated for " + c[1]);
            }
        }
    }

    /**
     * Mirror of the C++ {@code stream_stops_after_fatal_error}
     * (ondemand_document_stream_tests.cpp): a structural error abandons the current document's
     * iterator; document_stream must stop at that document and report its error instead of
     * walking the abandoned iterator without a parser. The exception-throwing JVM iteration
     * corresponds to upstream redelivering the broken document once and then ending.
     */
    @Test
    void streamStopsAfterFatalError() {
        StringBuilder lines = new StringBuilder("{\"a\" 1}\n");
        StringBuilder seq = new StringBuilder("\u001E{\"a\" 1}\n");
        StringBuilder commas = new StringBuilder("{\"a\" 1},");
        for (int i = 0; i < 20; i++) {
            lines.append("{\"b\":2}\n");
            seq.append("\u001E{\"b\":2}\n");
            commas.append("{\"b\":2},");
        }
        Object[][] cases = {
            {lines.toString(), StreamFormat.WHITESPACE_DELIMITED},
            {lines.toString(), StreamFormat.NEWLINE_DELIMITED},
            {seq.toString(), StreamFormat.JSON_SEQUENCE},
            {commas.toString(), StreamFormat.COMMA_DELIMITED},
        };
        for (Object[] c : cases) {
            byte[] json = ((String) c[0]).getBytes(StandardCharsets.UTF_8);
            for (long batchSize : new long[]{json.length, 64}) {
                try (OnDemandParser parser = new OnDemandParser()) {
                    OnDemandDocumentStream stream =
                            parser.iterateMany(json, batchSize, (StreamFormat) c[1]);
                    java.util.Iterator<OnDemandDocument> it = stream.iterator();
                    assertTrue(it.hasNext(), "input: " + c[1]);
                    OnDemandDocument doc = it.next();
                    // The broken first document fails while walking its fields. JVM container
                    // iterators report a fatal walk by ending with NoSuchElementException (their
                    // established convention); upstream C++ reports TAPE_ERROR straight out of
                    // unescaped_key(). Either way the shared iterator ends up abandoned.
                    assertThrows(java.util.NoSuchElementException.class, () -> {
                        for (OnDemandField field : doc.getObject()) {
                            field.unescapedKey();
                        }
                    }, "walk " + c[1] + " batch " + batchSize);
                    // …and advancing further stops the stream with that fatal error instead of
                    // walking past the broken document (which used to crash or misparse).
                    assertEquals(ErrorCode.TAPE_ERROR,
                            assertThrows(SimdjsonError.class, it::hasNext).error(),
                            "advance " + c[1] + " batch " + batchSize);
                }
            }
        }
    }

    /**
     * Mirror of the C++ {@code raw_json_token_in_truncated_last_document}
     * (ondemand_document_stream_tests.cpp): in the last batch of a stream, stage 1 stores the
     * end of the input at the end of the structural indexes and the start of the truncated
     * bytes (for truncated_bytes()) after it. The value after the ':' of an incomplete last
     * document then sits at the very end of the indexes, and its token length (next index minus
     * its own) used to wrap around to ~4 GB, so rawJsonToken()/toJsonString() read past the
     * input. The token at the end is simply empty.
     */
    @Test
    void rawJsonTokenInTruncatedLastDocument() {
        Object[][] cases = {
            {StreamFormat.WHITESPACE_DELIMITED, "},{\"\":\""},
            {StreamFormat.NEWLINE_DELIMITED, "},{\"\":\""},
            {StreamFormat.COMMA_DELIMITED, "},{\"\":\""},
            {StreamFormat.JSON_SEQUENCE, "},{\"\":\""},
            {StreamFormat.WHITESPACE_DELIMITED, "{\"a\":1}},{\"b\":"},
            {StreamFormat.JSON_SEQUENCE, "\u001e}\u001e{\"\":\""},
        };
        for (Object[] c : cases) {
            byte[] json = ((String) c[1]).getBytes(StandardCharsets.UTF_8);
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocumentStream stream =
                        parser.iterateMany(json, 1_000_000L, (StreamFormat) c[0]);
                boolean valueAtEnd = false;
                java.util.Iterator<OnDemandDocument> it = stream.iterator();
                int steps = 0;
                while (steps++ < 64 && it.hasNext()) {
                    OnDemandDocument doc = it.next();
                    // Read the first value of each document: in the last, incomplete document
                    // that value sits after ':' at the very end of the structural indexes. Its
                    // raw token must stay within the input (a wrap-around length would throw
                    // while copying bytes out of the buffer).
                    try {
                        OnDemandObject obj = doc.getObject();
                        java.util.Iterator<OnDemandField> fields = obj.iterator();
                        if (fields.hasNext()) {
                            OnDemandValue v = fields.next().value();
                            String token = v.rawJsonToken();
                            // An empty raw token can only come from a token starting at the end
                            // of the input for these pinned cases.
                            if (token.isEmpty()) {
                                valueAtEnd = true;
                            }
                        }
                    } catch (SimdjsonError expected) {
                        // Non-object documents and fatal walks move on, as in upstream.
                    } catch (java.util.NoSuchElementException expected) {
                        // Failed field iteration ends the object (fatal walk recorded).
                    }
                    // Read each document to its end, as an application logging it would: the
                    // stream then goes on to the incomplete last document.
                    doc.rewind();
                    try {
                        doc.toJsonString();
                    } catch (SimdjsonError expected) {
                        // Whole-document read failures (truncated last document) tolerated.
                    }
                    if (!doc.isAlive()) {
                        break;
                    }
                }
                if (c[0] == StreamFormat.JSON_SEQUENCE && ((String) c[1]).charAt(0) == '\u001e') {
                    // Since #3122 the last JSON-sequence batch runs generic boundary detection,
                    // so a record truncated by the end of the input never reaches stage 2: this
                    // row yields no token at the end of the input at all, and the whole tail of
                    // the cut record shows up in truncatedBytes(). (Upstream keeps walking this
                    // row under C++ error-guards; the JVM pin asserts the corrected outcome.)
                    assertFalse(valueAtEnd, "input: " + c[1] + " (" + c[0] + ")");
                    assertTrue(stream.truncatedBytes() > 0, "tail truncated for " + c[1]);
                } else {
                    assertTrue(valueAtEnd, "input: " + c[1] + " (" + c[0] + ")");
                }
            }
        }
    }

    /**
     * Mirror of the C++ {@code unfinished_document_at_batch_end}
     * (ondemand_document_stream_tests.cpp): a batch that stops before the end of the input ends
     * its structural indexes with the start of the next batch, which can be a string that does
     * not close within the batch. An invalid document whose brackets balance but which ends with
     * a ',' must not let On-Demand read that string: stage 1 leaves the document to the next
     * batch, where it is reported as TAPE_ERROR.
     */
    @Test
    void unfinishedDocumentAtBatchEnd() {
        String[] badDocs = {"[,1],", "{\"a\":,1},"};
        StreamFormat[] formats = {StreamFormat.WHITESPACE_DELIMITED, StreamFormat.NEWLINE_DELIMITED};
        try (OnDemandParser parser = new OnDemandParser()) {
            for (StreamFormat format : formats) {
                for (String bad : badDocs) {
                    String input = "[1] " + bad + "\"" + "x".repeat(40);
                    byte[] json = input.getBytes(StandardCharsets.UTF_8);
                    OnDemandDocumentStream stream = parser.iterateMany(json, 32, format);
                    java.util.Iterator<OnDemandDocument> it = stream.iterator();
                    assertTrue(it.hasNext(), "input: " + input);
                    OnDemandDocument first = it.next();
                    // The leading "[1]" document parses normally.
                    assertEquals(1L, first.getArray().iterator().next().getInt64(), "input: " + input);
                    // The batch boundary falls inside the unclosed string after the invalid
                    // document; walking on reports it as a tape error rather than reading past
                    // the buffer.
                    assertEquals(ErrorCode.TAPE_ERROR,
                            assertThrows(SimdjsonError.class, it::hasNext).error(),
                            "input: " + input);
                }
            }
        }
    }

    /**
     * Mirror of the C++ {@code json_sequence_unfinished_document_at_batch_end}
     * (ondemand_document_stream_tests.cpp): in a JSON text sequence the next batch starts at an
     * RS, which the On-Demand API never reads as a string, a container or a separator. But an
     * invalid last document may make it skip that RS as a value: what follows must not be the
     * next record, here a string that does not close within the batch.
     */
    @Test
    void jsonSequenceUnfinishedDocumentAtBatchEnd() {
        byte[] json = ("\u001E [\u001Etrue\"a\",\"" + "x".repeat(63)).getBytes(StandardCharsets.UTF_8);
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(json, 9, StreamFormat.JSON_SEQUENCE);
            boolean stoppedWithFatalWalk = false;
            int count = 0;
            try {
                for (OnDemandDocument doc : stream) {
                    if (++count > 2) {
                        break;
                    }
                    OnDemandArray array;
                    try {
                        array = doc.getArray();
                    } catch (SimdjsonError expected) {
                        // Non-array records move on, as in upstream (`continue`).
                        continue;
                    }
                    try {
                        for (OnDemandValue element : array) {
                            // No element of these degenerate records may read as a string: none
                            // of them stays within the batch, so none is a valid value.
                            assertThrows(SimdjsonError.class, element::getString);
                        }
                    } catch (SimdjsonError | java.util.NoSuchElementException fatalWalk) {
                        // The walk ended on a fatal error recorded by the shared iterator.
                    }
                }
            } catch (SimdjsonError endOfStream) {
                // Upstream's manual loop simply stops where the stream errors out.
                stoppedWithFatalWalk = true;
            }
            assertTrue(count >= 1 || stoppedWithFatalWalk,
                    "stream must yield the degenerate records without reading past the buffer");
        }
    }

    // ------------------------------------------------------------------ errors / misc

    @Test
    void iteratorRunsOutWithNoSuchElement() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(new byte[]{'1'});
            java.util.Iterator<OnDemandDocument> it = stream.iterator();
            assertTrue(it.hasNext());
            it.next();
            assertThrows(NoSuchElementException.class, it::next);
        }
    }

    @Test
    void stringDocuments() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "\"a\"\n\"b\"\n\"c\"\n";
            List<String> got = strings(parser.iterateMany(json.getBytes(StandardCharsets.UTF_8)));
            assertEquals(List.of("a", "b", "c"), got);
        }
    }

    @Test
    void multilineObjectAcrossLines() {
        try (OnDemandParser parser = new OnDemandParser()) {
            // Pretty-printed multi-line JSON documents in whitespace-delimited mode: a single
            // document may span many lines.
            String json = "{\n  \"a\": 1,\n  \"b\": [1, 2]\n}\n{\n  \"a\": 2\n}\n";
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(json.getBytes(StandardCharsets.UTF_8))) {
                got.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L), got);
        }
    }

    @Test
    void matchesDomStream() {
        // Cross-validate the on-demand and DOM document streams (issue #11 testing list).
        String json = "{\"a\":1}\n{\"a\":2}\n{\"a\":3}\n";
        try (OnDemandParser od = new OnDemandParser();
             org.simdjson.dom.DomParser dom = new org.simdjson.dom.DomParser()) {
            List<Long> odVals = new ArrayList<>();
            for (OnDemandDocument doc : od.iterateMany(json.getBytes(StandardCharsets.UTF_8))) {
                odVals.add(doc.atKey("a").getInt64());
            }
            List<Long> domVals = new ArrayList<>();
            for (org.simdjson.dom.DomElement doc : dom.parseMany(json.getBytes(StandardCharsets.UTF_8))) {
                domVals.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), odVals);
            assertEquals(odVals, domVals);
        }
    }

    /**
     * Mirror of the C++ {@code truncated_bytes_filtered_formats}
     * (ondemand_document_stream_tests.cpp): {@code truncatedBytes()} must also be right for
     * the formats whose stage-1 filter compacts the structural index in place (JSON sequence
     * and comma-delimited). Before the fix the compacted slot past the end held a stale
     * pre-compaction index, so these values were meaningless. Checked on both backends, as
     * upstream does in one table.
     */
    @Test
    void truncatedBytesFilteredFormats() {
        // {format, json, batch size, expected documents, expected truncated bytes}
        Object[][] cases = {
            {StreamFormat.JSON_SEQUENCE, "\u001e{\"a\":1}\n\u001e[2]\n", 1_000_000L, 2, 0L},
            {StreamFormat.JSON_SEQUENCE, "\u001e{\"a\":1}\n\u001e[2]", 1_000_000L, 2, 0L},
            {StreamFormat.JSON_SEQUENCE, "\u001e{\"a\":1}\n", 1_000_000L, 1, 0L},
            {StreamFormat.JSON_SEQUENCE, "\u001e{\"a\":1}", 1_000_000L, 1, 0L},
            {StreamFormat.JSON_SEQUENCE, "\u001e{\"a\":1}\n\u001e" + "4\n", 1_000_000L, 2, 0L},
            {StreamFormat.JSON_SEQUENCE, "\u001e" + "3\n\u001e" + "4\n", 1_000_000L, 2, 0L},
            {StreamFormat.JSON_SEQUENCE,
                "\u001e{\"a\":1}\n\u001e{\"b\":2}\n\u001e{\"c\":3}\n\u001e[1,2,3,4]\n", 32L, 4, 0L},
            {StreamFormat.COMMA_DELIMITED, "{\"a\":1},{\"b\":2}", 1_000_000L, 2, 0L},
            {StreamFormat.COMMA_DELIMITED, "1,2,3", 1_000_000L, 3, 0L},
            {StreamFormat.COMMA_DELIMITED, "{\"a\":1}", 1_000_000L, 1, 0L},
            {StreamFormat.COMMA_DELIMITED, "{\"a\":1},{\"b\":2},{\"c\":3},[1,2,3,4],5,6", 32L, 6, 0L},
            {StreamFormat.COMMA_DELIMITED, "{\"a\":1},{\"b\":", 1_000_000L, 1, 5L},
            {StreamFormat.COMMA_DELIMITED, "1,2,\"abc", 1_000_000L, 2, 4L},
            {StreamFormat.JSON_SEQUENCE, "\u001e" + "1\n\u001e" + "2\n\u001e \"abc", 1_000_000L, 2, 4L},
            {StreamFormat.COMMA_DELIMITED_ARRAY, "[{\"a\":1},{\"b\":2},3]", 1_000_000L, 3, 0L},
        };
        for (Object[] c : cases) {
            StreamFormat format = (StreamFormat) c[0];
            byte[] json = ((String) c[1]).getBytes(StandardCharsets.UTF_8);
            long batchSize = (Long) c[2];
            int docs = (Integer) c[3];
            long truncated = (Long) c[4];
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocumentStream stream = parser.iterateMany(json, batchSize, format);
                int counter = 0;
                for (OnDemandDocument ignored : stream) {
                    assertEquals(ErrorCode.SUCCESS, stream.error(), "OD error for " + c[1]);
                    counter++;
                }
                assertEquals(docs, counter, "OD documents for " + c[1]);
                assertEquals(truncated, stream.truncatedBytes(), "OD truncatedBytes for " + c[1]);
            }
            try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
                org.simdjson.dom.DomDocumentStream stream = parser.parseMany(json, batchSize, format);
                int counter = 0;
                for (org.simdjson.dom.DomElement ignored : stream) {
                    assertEquals(ErrorCode.SUCCESS, stream.error(), "DOM error for " + c[1]);
                    counter++;
                }
                assertEquals(docs, counter, "DOM documents for " + c[1]);
                assertEquals(truncated, stream.truncatedBytes(), "DOM truncatedBytes for " + c[1]);
            }
        }
    }

    /**
     * Mirror of the C++ {@code json_sequence_string_record_at_batch_end}
     * (ondemand_document_stream_tests.cpp): in RFC 7464 form a string record starts right after
     * its RS ({@code \x1e"abc"...}). The scanner reads RS as a scalar byte, so it indexes the RS
     * and not the quote that follows it; when such a batch ends inside the string, dropping the
     * last structural index must keep that RS, or the whole batch looks like one unfinished
     * record and the stream reports CAPACITY although every record fits. A batch that ends
     * inside such a string must stop before its RS. Checked on both backends, as upstream does.
     */
    @Test
    void jsonSequenceStringRecordAtBatchEnd() {
        // {json, batch size, expected documents, expected truncated bytes}
        Object[][] cases = {
            {"\u001e[1,2,3,4,5,6,7,8]\n\u001e\"abcdefghij\"\n", 24L, 2, 0L},
            {"\u001e[1,2,3,4,5,6,7,8]\n\u001e\u001e\"abcdefghij\"\n", 24L, 2, 0L},
            {"\u001e1\n\u001e2\n\u001e\"abc", 1_000_000L, 2, 4L},
        };
        for (Object[] c : cases) {
            byte[] json = ((String) c[0]).getBytes(StandardCharsets.UTF_8);
            long batchSize = (Long) c[1];
            int docs = (Integer) c[2];
            long truncated = (Long) c[3];
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocumentStream stream =
                        parser.iterateMany(json, batchSize, StreamFormat.JSON_SEQUENCE);
                int counter = 0;
                for (OnDemandDocument ignored : stream) {
                    assertEquals(ErrorCode.SUCCESS, stream.error(), "OD error for " + c[0]);
                    counter++;
                }
                assertEquals(docs, counter, "OD documents for " + c[0]);
                assertEquals(truncated, stream.truncatedBytes(), "OD truncatedBytes for " + c[0]);
            }
            try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
                org.simdjson.dom.DomDocumentStream stream =
                        parser.parseMany(json, batchSize, StreamFormat.JSON_SEQUENCE);
                int counter = 0;
                for (org.simdjson.dom.DomElement ignored : stream) {
                    assertEquals(ErrorCode.SUCCESS, stream.error(), "DOM error for " + c[0]);
                    counter++;
                }
                assertEquals(docs, counter, "DOM documents for " + c[0]);
                assertEquals(truncated, stream.truncatedBytes(), "DOM truncatedBytes for " + c[0]);
            }
        }
    }

    /**
     * Mirror of the C++ {@code json_sequence_truncated_last_record}
     * (ondemand_document_stream_tests.cpp): the padding may hold anything — here digits.
     * A final JSON-sequence record truncated by the end of the input must not be handed
     * to stage 2 as if it were complete, because its cut number would consume those
     * padding digits ({@code \u001e[1} parsing as {@code [1000...]}). Leave it to
     * truncatedBytes(), as streaming_final does. Checked on both backends.
     */
    @Test
    void jsonSequenceTruncatedLastRecord() {
        byte[] json = "\u001e[5]\n\u001e[1".getBytes(StandardCharsets.UTF_8);
        byte[] buffer = java.util.Arrays.copyOf(json,
                json.length + org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING);
        java.util.Arrays.fill(buffer, json.length, buffer.length, (byte) '0');
        java.lang.foreign.MemorySegment segment = java.lang.foreign.MemorySegment.ofArray(buffer);
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(
                    new org.simdjson.PaddedStringView(segment, json.length, buffer.length),
                    1000, StreamFormat.JSON_SEQUENCE);
            java.util.Iterator<OnDemandDocument> it = stream.iterator();
            assertTrue(it.hasNext(), "first document");
            assertEquals(5L, it.next().getArray().iterator().next().getInt64());
            assertFalse(it.hasNext(), "the truncated record must not reach stage 2");
            assertEquals(2L, stream.truncatedBytes(), "truncated '\u001e[1'");
        }
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(
                    new org.simdjson.PaddedStringView(segment, json.length, buffer.length),
                    1000, StreamFormat.JSON_SEQUENCE);
            int counter = 0;
            long x = -1;
            for (org.simdjson.dom.DomElement doc : stream) {
                x = doc.at(0).getInt64();
                counter++;
            }
            assertEquals(1, counter, "documents");
            assertEquals(5L, x);
            assertEquals(2L, stream.truncatedBytes(), "truncated '\u001e[1'");
        }
    }

    /**
     * Mirror of the C++ {@code complete_document_before_next_batch_punctuation}
     * (ondemand_document_stream_tests.cpp): a finished document at the end of a batch is part
     * of this batch; the first byte of the next batch is not one of its tokens, even when that
     * byte is ',', ':', ']' or '}' (#2963).
     */
    @Test
    void completeDocumentBeforeNextBatchPunctuation() {
        StringBuilder json = new StringBuilder("{\"k\":\"abcdefghijklmno\"}");
        while (json.length() < 32) {
            json.append(' ');
        }
        json.append(",{\"z\":2}");
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(
                    json.toString().getBytes(StandardCharsets.UTF_8), 32,
                    StreamFormat.WHITESPACE_DELIMITED);
            java.util.Iterator<OnDemandDocument> it = stream.iterator();
            assertTrue(it.hasNext(), "the completed first document stays in its batch");
            assertEquals("abcdefghijklmno", it.next().getObject().atKey("k").getString());
        }
    }

    /**
     * Mirror of the C++ {@code white_space_before_string_cut_by_batch}
     * (ondemand_document_stream_tests.cpp): with batch size 32 the second batch starts
     * with white space and cuts a 26-byte string. The string fits in a batch that starts
     * at its quote, as an array would: where only the cut string stands in the way, stage
     * 1 must report an empty batch that resumes at the quote (#3095), not CAPACITY.
     */
    @Test
    void whiteSpaceBeforeStringCutByBatch() {
        byte[] json = ("\"a\"" + " ".repeat(40) + "\"" + "x".repeat(24) + "\" \"b\"")
                .getBytes(StandardCharsets.UTF_8);
        int[] expectedIndex = {0, 43, 70};
        String[] expectedValue = {"a", "x".repeat(24), "b"};
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream =
                    parser.iterateMany(json, 32, StreamFormat.WHITESPACE_DELIMITED);
            java.util.List<Integer> indexes = new ArrayList<>();
            java.util.List<String> values = new ArrayList<>();
            int count = 0;
            for (OnDemandDocument doc : stream) {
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
     * (ondemand_document_stream_tests.cpp): a comma-delimited batch starts after the root
     * comma that ends the previous batch; when it holds white space and the start of a
     * document that it cuts, with no root comma, stage 1 must resume at the document
     * instead of claiming the batch is one too-big record (#3095). Checked for both a
     * cut string and a cut array.
     */
    @Test
    void whiteSpaceBeforeDocumentCutByCommaDelimitedBatch() {
        String quoted = "\"" + "x".repeat(24) + "\"";
        String[] cut = {quoted, "[1,2,3,4,5,6,7,8,9,10,11]"};
        for (String doc0 : cut) {
            byte[] json = ("\"a\"," + " ".repeat(40) + doc0 + ", \"b\"")
                    .getBytes(StandardCharsets.UTF_8);
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocumentStream stream =
                        parser.iterateMany(json, 32, StreamFormat.COMMA_DELIMITED);
                int count = 0;
                for (OnDemandDocument doc : stream) {
                    assertTrue(count < 3, "input: " + doc0);
                    int index = stream.currentIndex();
                    String raw = doc.rawJson();
                    if (count == 1) {
                        assertEquals(44, index, "second document index for " + doc0);
                        assertEquals(doc0, raw.trim(), "second document raw JSON for " + doc0);
                    }
                    count++;
                }
                assertEquals(3, count, "documents for " + doc0);
            }
        }
    }

    /**
     * Mirror of the C++ {@code trailing_whitespace_as_padding} / {@code check_trailing_whitespace}
     * (tests/dom/padding_contents_tests.cpp): a padded_string_view whose only padding is white
     * space counted as document content behaves like white-space-less garbage — the parsers may
     * read up to SIMDJSON_PADDING bytes past the end unconditionally (numbers peek ahead, streams
     * probe the next structural), so with no real capacity past its length they read past the end
     * of the buffer instead of stopping cleanly at the document. A view ending in enough white
     * space passes hasSufficientPadding(), but every entry point that takes a
     * padded_string_view must first move that white space into the padding via
     * useTrailingWhitespaceAsPadding(): the same result and the same error code as over an
     * equivalent owning padded buffer, on DOM parse_many, On-Demand iterate and both backends'
     * document streams. Also checks the trimmed-length contract: after the call the document is
     * shortened by exactly the missing padding, which becomes the view's own padding.
     */
    @Test
    void trailingWhitespaceIsPaddingNotContent() {
        String[] shapes = {"7", "\"a\"", "[ ]", "{\"k\":\"v\"}", "null"};
        int[] extras = {1, 8, 63, 64, 65}; // pad each shape across block boundaries
        for (char ws : new char[]{' ', '\n'}) {
            for (String shape : shapes) {
                for (int extra : extras) {
                    // Documents whose own text ends right before `extra` white-space bytes; the
                    // whole tail stands in for the missing SIMDJSON_PADDING.
                    String json = switch (shape) {
                        case "7" -> "7".repeat(1 + extra);
                        case "\"a\"" -> "\"" + "a".repeat(1 + extra) + "\"";
                        case "[ ]" -> "[" + " ".repeat(extra) + "]";
                        case "{\"k\":\"v\"}" -> "{\"k\":\"" + "v".repeat(1 + extra) + "\"}";
                        default -> "null" + " ".repeat(extra);
                    };
                    checkTrailingWhitespace(json, ws);
                }
            }
        }
    }

    /** One row of the upstream check_trailing_whitespace table, over every padded_string_view entry point. */
    private static void checkTrailingWhitespace(String json, char ws) {
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        String label = "<" + json.substring(0, Math.min(json.length(), 24)) + "> ws=" + (int) ws;
        // The reference behaviour: an owning padded copy (real padding past the content).
        int len = raw.length + org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING;
        byte[] buf = java.util.Arrays.copyOf(raw, len);
        java.util.Arrays.fill(buf, raw.length, len, (byte) ws);
        java.lang.foreign.MemorySegment segment = java.lang.foreign.MemorySegment.ofArray(buf);
        String odIterateRef;
        String odStreamRef;
        String domStreamRef;
        org.simdjson.PaddedStringView clean = new org.simdjson.PaddedStringView(segment, raw.length, len);
        // The digest also carries sizeInBytes(): the view under test hands the parser a
        // longer nominal input, and only the trim brings that back to the document size.
        try (OnDemandParser parser = new OnDemandParser()) {
            odIterateRef = renderer(() -> parser.iterate(clean).toJsonString());
            odStreamRef = renderer(() -> {
                StringBuilder sb = new StringBuilder();
                OnDemandDocumentStream stream = parser.iterateMany(clean, 1 << 20,
                        StreamFormat.WHITESPACE_DELIMITED);
                for (OnDemandDocument doc : stream) {
                    sb.append(doc.toJsonString());
                }
                return sb.append('|').append(stream.sizeInBytes()).toString();
            });
        }
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            domStreamRef = renderer(() -> {
                StringBuilder sb = new StringBuilder();
                org.simdjson.dom.DomDocumentStream stream = parser.parseMany(clean, 1 << 20,
                        StreamFormat.WHITESPACE_DELIMITED);
                for (org.simdjson.dom.DomElement doc : stream) {
                    sb.append(doc.toJsonString());
                }
                return sb.append('|').append(stream.sizeInBytes()).toString();
            });
        }

        // The view under test: capacity ends exactly at the content end, and the last
        // SIMDJSON_PADDING bytes of the content are white space standing in for the
        // missing padding (exactly what hasSufficientPadding() blesses). Every entry
        // point gets a fresh view: they consume the borrowed view's fields.
        java.util.function.Supplier<org.simdjson.PaddedStringView> wsView =
                () -> new org.simdjson.PaddedStringView(segment, len, len);

        // Trimmed-length contract: the white space moves from content to padding.
        org.simdjson.PaddedStringView trim = wsView.get();
        assertTrue(trim.hasSufficientPadding(), "hasSufficientPadding " + label);
        assertTrue(trim.useTrailingWhitespaceAsPadding(), "useTrailingWhitespaceAsPadding " + label);
        assertEquals(raw.length, trim.length(), "trimmed length " + label);
        assertEquals(org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING, trim.padding(),
                "new padding " + label);
        // An already sufficiently padded view is left alone.
        org.simdjson.PaddedStringView full = new org.simdjson.PaddedStringView(
                segment, len, len + org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING);
        assertFalse(full.useTrailingWhitespaceAsPadding(), "no-op when padded " + label);
        assertEquals(len, full.length(), "length kept " + label);

        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(odIterateRef, renderer(() -> parser.iterate(wsView.get()).toJsonString()),
                    "OD iterate " + label);
            assertEquals(odStreamRef, renderer(() -> {
                StringBuilder sb = new StringBuilder();
                OnDemandDocumentStream stream = parser.iterateMany(wsView.get(), 1 << 20,
                        StreamFormat.WHITESPACE_DELIMITED);
                for (OnDemandDocument doc : stream) {
                    sb.append(doc.toJsonString());
                }
                return sb.append('|').append(stream.sizeInBytes()).toString();
            }), "OD iterateMany " + label);
        }
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            assertEquals(domStreamRef, renderer(() -> {
                StringBuilder sb = new StringBuilder();
                org.simdjson.dom.DomDocumentStream stream = parser.parseMany(wsView.get(), 1 << 20,
                        StreamFormat.WHITESPACE_DELIMITED);
                for (org.simdjson.dom.DomElement doc : stream) {
                    sb.append(doc.toJsonString());
                }
                return sb.append('|').append(stream.sizeInBytes()).toString();
            }), "DOM parseMany " + label);
        }
    }

    /** Runs a parse body, returning its rendering or the failure as an error code. */
    private static String renderer(java.util.function.Supplier<String> body) {
        try {
            return body.get();
        } catch (SimdjsonError e) {
            return "!" + e.error();
        }
    }
}
