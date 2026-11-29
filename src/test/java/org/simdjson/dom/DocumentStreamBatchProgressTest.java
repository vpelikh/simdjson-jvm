package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;
import org.simdjson.ondemand.OnDemandParser;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression test for a document-stream infinite loop.
 *
 * <p>When a partial (non-final) batch of a whitespace-delimited stream contained only whitespace
 * followed by an incomplete document, {@code stage1} reported {@code EMPTY} but left
 * {@code n_structural_indexes} at its pre-truncation value. {@code document_stream::next_batch_start}
 * then re-derived the previous boundary, so the same batch was re-parsed forever and iteration
 * never terminated. The final-batch path had the same problem for each stream format.
 *
 * <p>The fix publishes the structural-index count before returning {@code EMPTY}, matching the
 * C++ {@code parser.n_structural_indexes = 0; return EMPTY;}. This was found by the Jazzer
 * {@code ndjson} fuzz target (input {@code 20.1002<30 tab>[\t\t.\t\t} with a 32-byte batch).
 *
 * <p>Iteration runs on a worker thread bounded by a join timeout rather than {@code @Timeout},
 * because a tight CPU loop does not respond to thread interruption.
 *
 * <p>The last section ports upstream {@code unclosed_string_keeps_earlier_errors()} from
 * {@code tests/ondemand/ondemand_error_tests.cpp}, which keeps stage 1 from letting an
 * unclosed string hide utf-8 errors: when the input ends inside a string,
 * {@code json_structural_indexer::finish()} must not return {@code UNCLOSED_STRING} blindly — a
 * genuine {@code UTF8_ERROR} or {@code UNESCAPED_CHARS} in the bytes that WERE complete outranks
 * it, while a character chopped exactly by the end of the input belongs to the unclosed string
 * and is still tolerated.
 */
class DocumentStreamBatchProgressTest {

    private static final long JOIN_MILLIS = 10_000;

    /** Runs {@code body} on a daemon thread; fails if it does not finish within the join budget. */
    private static void mustTerminate(String label, Runnable body) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                failure.set(t);
            }
        }, label);
        worker.setDaemon(true);
        worker.start();
        try {
            worker.join(JOIN_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        assertTrue(!worker.isAlive(),
                label + " did not terminate within " + JOIN_MILLIS + " ms (document-stream loop?)");
        Throwable t = failure.get();
        if (t instanceof SimdjsonError expected) {
            // A rejection during iteration is an acceptable outcome for these inputs.
            return;
        }
        assertTrue(t == null, () -> label + " threw " + t);
    }

    @Test
    void partialBatchWithOnlyWhitespaceThenIncompleteDocumentTerminates() {
        // A batch smaller than the trailing document must still make progress and terminate.
        String json = "20.1002" + "\t".repeat(30) + "[\t\t.\t\t";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        mustTerminate("partial-batch", () -> {
            try (DomParser parser = new DomParser();
                 DomDocumentStream stream = parser.parseMany(bytes, 32, StreamFormat.WHITESPACE_DELIMITED)) {
                for (DomElement ignored : stream) {
                    // iterate to completion
                }
            }
        });
    }

    @Test
    void leadingWhitespaceThenDocumentLargerThanBatchTerminates() {
        String json = "\t".repeat(40) + "[\"a very long document that does not fit in the batch\"]";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        mustTerminate("oversized-document", () -> {
            try (DomParser parser = new DomParser();
                 DomDocumentStream stream = parser.parseMany(bytes, 32, StreamFormat.WHITESPACE_DELIMITED)) {
                for (DomElement ignored : stream) {
                    // iterate to completion
                }
            }
        });
    }

    @Test
    void allWhitespaceFinalBatchTerminates() {
        // The final batch contains only whitespace (n == 0): stage1 returns EMPTY and, before the
        // fix, left a stale structural-index count that made the stream re-parse it forever.
        String json = "\r\u0000" + "\n".repeat(70) + "6" + "\n".repeat(20) + "6";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        mustTerminate("all-whitespace-final-batch", () -> {
            try (DomParser parser = new DomParser();
                 DomDocumentStream stream = parser.parseMany(bytes, 32, StreamFormat.WHITESPACE_DELIMITED)) {
                for (DomElement ignored : stream) {
                    // iterate to completion
                }
            }
        });
    }

    @Test
    void finalBatchOfTrailingGarbageTerminatesForEveryFormat() {
        // Trailing unterminated garbage is ignored in the final batch; the stream must stop.
        String json = "1 2 [3";
        for (StreamFormat format : new StreamFormat[]{
                StreamFormat.WHITESPACE_DELIMITED, StreamFormat.COMMA_DELIMITED}) {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            mustTerminate("trailing-garbage-" + format, () -> {
                try (DomParser parser = new DomParser();
                     DomDocumentStream stream = parser.parseMany(bytes, 32, format)) {
                    for (DomElement ignored : stream) {
                        // iterate to completion
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------
    // Unclosed strings must not hide earlier encoding errors. Ports
    // unclosed_string_keeps_earlier_errors() from ondemand_error_tests.cpp, where
    // json_structural_indexer::finish bails out on UNCLOSED_STRING only after
    // consulting unescaped_chars_error and re-running
    // generic_validate_utf8 over trim_partial_utf8(buf, len).
    // ------------------------------------------------------------------

    /** Two bytes that are invalid UTF-8 anywhere: C0 is never a valid lead byte. */
    private static final byte[] OVERLONG_C0_AF = {(byte) 0xc0, (byte) 0xaf};
    /** A 2-byte character chopped exactly by the end of input: part of the unclosed string. */
    private static final byte[] CUT_E6_9D = {(byte) 0xe6, (byte) 0x9d};
    /** é as complete, valid UTF-8 (upstream expects doc["a"] == this in incomplete-json mode). */
    private static final byte[] COMPLETE_C3_A9 = {(byte) 0xc3, (byte) 0xa9};

    /** Builds the upstream payload {@code {"a":"<head>"} + tail}, tail being {@code ","b":"}+pad x's. */
    private static byte[] unclosed(byte[] headBytes, String headText, int pad, byte[]... extra) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(headText.getBytes(StandardCharsets.UTF_8));
        out.writeBytes(headBytes);
        out.writeBytes(("\",\"b\":\"" + "x".repeat(pad)).getBytes(StandardCharsets.UTF_8));
        for (byte[] part : extra) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    /** Asserts both single-document backends surface exactly {@code expected} (C++ parser.iterate). */
    private static void assertBothBackends(String label, ErrorCode expected, byte[] json,
                                           DomParser dom, OnDemandParser onDemand) {
        SimdjsonError domError =
                assertThrows(SimdjsonError.class, () -> dom.parse(json), label + " [dom]");
        assertEquals(expected, domError.error(), label + " [dom]");
        SimdjsonError onDemandError = assertThrows(SimdjsonError.class, () -> onDemand.iterate(json),
                label + " [on-demand]");
        assertEquals(expected, onDemandError.error(), label + " [on-demand]");
    }

    @Test
    void unclosedStringKeepsEarlierErrors() {
        // Upstream loops pad over [0, 130) so the end falls on each side of a 64-byte block:
        // the cut character must be tolerated wherever it sits, and the real defects — which live
        // at fixed offsets inside the first string — must be reported no matter the padding.
        try (DomParser dom = new DomParser(); OnDemandParser onDemand = new OnDemandParser()) {
            for (int pad = 0; pad < 130; pad++) {
                String suffix = " pad=" + pad;
                // Vary the length so that the end falls on each side of a 64-byte block.
                assertBothBackends("bad utf-8" + suffix, ErrorCode.UTF8_ERROR,
                        unclosed(new byte[]{(byte) 0xff, (byte) 0xfe}, "{\"a\":\"", pad), dom, onDemand);
                assertBothBackends("overlong" + suffix, ErrorCode.UTF8_ERROR,
                        unclosed(OVERLONG_C0_AF, "{\"a\":\"", pad), dom, onDemand);
                assertBothBackends("control char" + suffix, ErrorCode.UNESCAPED_CHARS,
                        unclosed(new byte[0], "{\"a\":\"x\ny", pad), dom, onDemand);
                // A character cut by the end of the input belongs to the unclosed string:
                // still UNCLOSED_STRING, matching ASSERT_ERROR(parser.iterate(cut), UNCLOSED_STRING).
                assertBothBackends("cut final character" + suffix, ErrorCode.UNCLOSED_STRING,
                        unclosed(COMPLETE_C3_A9, "{\"a\":\"", pad, CUT_E6_9D), dom, onDemand);
                // Plain unterminated-but-valid stays UNCLOSED_STRING (the regression guard for
                // the new precedence checks; cf. upstream cutting bad_utf8 but with valid content).
                assertBothBackends("plain unterminated" + suffix, ErrorCode.UNCLOSED_STRING,
                        unclosed(new byte[0], "{\"a\":\"unfinished", pad), dom, onDemand);
            }
        }
    }
}