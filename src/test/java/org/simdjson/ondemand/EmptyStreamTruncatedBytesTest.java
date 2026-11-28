package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.StreamFormat;
import org.simdjson.dom.DomDocumentStream;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.internal.SimdjsonConstants;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Mirrors upstream {@code truncated_empty_stream_reused_parser()} (simdjson#2887): an input with
 * no document bytes must report zero truncated bytes even when the parser already ran a stream
 * whose tail was cut short. Stage 1 returns EMPTY on such input before it writes the index
 * sentinels that {@code truncatedBytes()} subtracts, so without the guard a reused parser repeats
 * the previous stream's value (or wraps it to 4294967295).
 */
class EmptyStreamTruncatedBytesTest {

    private static final byte[] TRUNCATED =
            "{\"a\":1} {\"b\":2} {\"c\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] EMPTY = new byte[0];
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final byte[] EMPTY_ARRAY = "[]".getBytes(StandardCharsets.UTF_8);

    private static Object[][] emptyInputs() {
        return new Object[][]{
            {EMPTY, StreamFormat.WHITESPACE_DELIMITED},
            {EMPTY, StreamFormat.JSON_SEQUENCE},
            {EMPTY, StreamFormat.COMMA_DELIMITED},
            {EMPTY_ARRAY, StreamFormat.COMMA_DELIMITED_ARRAY},
            {BOM, StreamFormat.WHITESPACE_DELIMITED},
        };
    }

    @Test
    void domStreamReportsNoTruncatedBytesOnEmptyInput() {
        try (DomParser parser = new DomParser()) {
            DomDocumentStream warm = parser.parseMany(TRUNCATED);
            int seen = 0;
            for (DomElement doc : warm) {
                seen++;
            }
            assertEquals(2, seen);
            assertEquals(5, warm.truncatedBytes(), "cut-off `{\"c\":` stays unparsed");

            for (Object[] input : emptyInputs()) {
                DomDocumentStream stream = parser.parseMany((byte[]) input[0],
                        SimdjsonConstants.DEFAULT_BATCH_SIZE, (StreamFormat) input[1]);
                int docs = 0;
                for (DomElement ignored : stream) {
                    docs++;
                }
                assertEquals(0, docs, "doc count for " + input[1]);
                assertEquals(0, stream.truncatedBytes(), "truncatedBytes for " + input[1]);
            }
        }
    }

    @Test
    void onDemandStreamReportsNoTruncatedBytesOnEmptyInput() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream warm = parser.iterateMany(TRUNCATED);
            int seen = 0;
            for (OnDemandDocument ignored : warm) {
                seen++;
            }
            assertEquals(2, seen);
            assertEquals(5, warm.truncatedBytes(), "cut-off `{\"c\":` stays unparsed");

            for (Object[] input : emptyInputs()) {
                OnDemandDocumentStream stream = parser.iterateMany((byte[]) input[0],
                        SimdjsonConstants.DEFAULT_BATCH_SIZE, (StreamFormat) input[1]);
                int docs = 0;
                for (OnDemandDocument ignored : stream) {
                    docs++;
                }
                assertEquals(0, docs, "doc count for " + input[1]);
                assertEquals(0, stream.truncatedBytes(), "truncatedBytes for " + input[1]);
            }
        }
    }
}
