package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.PaddedStringView;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mirrors upstream {@code document_stream_tests::stream_does_not_read_past_batch}: stage 2
 * must stay bound to the batch in {@code parse_many} whenever the sentinel is risky.
 *
 * <p>Stage 1 cuts a batch after the last document that looks complete and leaves a sentinel
 * structural index past it. The byte at that index is not part of the batch: it is the next
 * document, the caller's padding, or the {@code ]} that comma-delimited-array mode strips. When
 * it reads like a closer ({@code ,}, {@code :}, {@code ]}, {@code }}) an invalid tail such as
 * {@code [2} before a truncated {@code [[} could be accepted as {@code [2]}, and stage 2 walks
 * stale structural indexes past the batch — into dropped unclosed strings and, over there, past
 * the buffer into a secret planted behind the padding. Here every successfully parsed document
 * must be one of the {@code [0]} records, never a phantom {@code [2]}, and the corrupt tail must
 * always surface as an error.
 */
class DomStreamSentinelBatchTest {

    /** A recognizable payload planted right past the declared padding, mirroring upstream. */
    private static final String SECRET = "SECRET-api-key-0123456789\"";

    private record TestCase(String name, String input, byte nextByte, StreamFormat format) {
    }

    private static String repeat(String unit, int times) {
        return unit.repeat(times);
    }

    @Test
    void streamDoesNotReadPastBatch() {
        String wsPrefix = repeat("[0] ", 100);
        String commaPrefix = repeat("[0],", 100);
        String rsPrefix = repeat("\u001e[0]\n", 100);
        TestCase[] cases = {
                new TestCase("comma_delimited_array", "[[2[[", (byte) 0,
                        StreamFormat.COMMA_DELIMITED_ARRAY),
                new TestCase("comma_delimited_array, long", "[" + commaPrefix + "[[2[[", (byte) 0,
                        StreamFormat.COMMA_DELIMITED_ARRAY),
                new TestCase("whitespace_delimited, ] padding", "[2[[", (byte) ']',
                        StreamFormat.WHITESPACE_DELIMITED),
                new TestCase("whitespace_delimited, ] padding, long", wsPrefix + "[2[[", (byte) ']',
                        StreamFormat.WHITESPACE_DELIMITED),
                new TestCase("whitespace_delimited, , padding", "[2[[", (byte) ',',
                        StreamFormat.WHITESPACE_DELIMITED),
                new TestCase("json_sequence, ] padding", "\u001e[2[[", (byte) ']',
                        StreamFormat.JSON_SEQUENCE),
                new TestCase("json_sequence, ] padding, long", rsPrefix + "\u001e[2[[", (byte) ']',
                        StreamFormat.JSON_SEQUENCE),
                new TestCase("comma_delimited, ] padding", "[2[[", (byte) ']',
                        StreamFormat.COMMA_DELIMITED),
                new TestCase("comma_delimited, ] padding, long", commaPrefix + "[2[[", (byte) ']',
                        StreamFormat.COMMA_DELIMITED),
                new TestCase("comma_delimited, , padding", "[2[[", (byte) ',',
                        StreamFormat.COMMA_DELIMITED),
        };
        for (TestCase c : cases) {
            for (long batchSize : new long[] {1_000_000L, 64L}) {
                runOne(c, batchSize);
            }
        }
    }

    private void runOne(TestCase c, long batchSize) {
        byte[] input = c.input().getBytes(StandardCharsets.UTF_8);
        int len = input.length;
        int padding = SimdjsonConstants.SIMDJSON_PADDING;
        byte[] secret = SECRET.getBytes(StandardCharsets.UTF_8);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buffer = arena.allocate(len + padding + secret.length);
            MemorySegment.copy(input, 0, buffer, ValueLayout.JAVA_BYTE, 0, len);
            buffer.set(ValueLayout.JAVA_BYTE, len, c.nextByte());
            MemorySegment.copy(secret, 0, buffer, ValueLayout.JAVA_BYTE, len + padding, secret.length);
            PaddedStringView view = new PaddedStringView(buffer, len, len + padding);

            List<String> docs = new ArrayList<>();
            boolean gotError = false;
            try (DomParser parser = new DomParser()) {
                // The borrowed view must stay alive for iteration only; creating the stream can
                // already reject a malformed comma-delimited-array wrapper with a clean error,
                // which likewise counts as failing closed.
                try (DomDocumentStream stream = parser.parseMany(view, batchSize, c.format())) {
                    Iterator<DomElement> it = stream.iterator();
                    while (it.hasNext()) {
                        docs.add(it.next().toJsonString());
                    }
                } catch (SimdjsonError expected) {
                    gotError = true;
                }
            }
            String where = c.name() + " (batch size " + batchSize + ")";
            for (String doc : docs) {
                assertEquals("[0]", doc, where + ": unexpected document");
            }
            assertTrue(gotError, where + ": expected an error");
        }
    }
}
