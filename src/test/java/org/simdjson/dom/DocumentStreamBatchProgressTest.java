package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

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
}