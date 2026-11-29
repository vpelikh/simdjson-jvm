package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for the document-stream hardening
 * ("More secure document stream"): a root scalar that reaches a partial-window boundary must not
 * be truncated, an EMPTY batch must still advance the next-batch offset, and {@code max_depth == 0}
 * must be rejected.
 */
class DomDocumentStreamSecurityTest {

    /** A root scalar token reaching the end of a partial window must not be split. */
    @Test
    void scalarAtWindowBoundary() {
        String[] tokens = {"100000", "true", "false", "null"};
        for (String token : tokens) {
            StringBuilder raw = new StringBuilder();
            for (int k = 0; k < 12; k++) {
                raw.append(token).append('\n');
            }
            for (int window = 32; window <= 96; window++) {
                try (DomParser parser = new DomParser()) {
                    List<String> got = new ArrayList<>();
                    for (DomElement doc : parser.parseMany(
                            raw.toString().getBytes(StandardCharsets.UTF_8), window)) {
                        got.add(doc.toJsonString());
                    }
                    List<String> expected = new ArrayList<>();
                    for (int k = 0; k < 12; k++) {
                        expected.add(token);
                    }
                    assertEquals(expected, got, "token=" + token + " window=" + window);
                }
            }
        }
    }

    /** Complete streams report zero truncated bytes. */
    @Test
    void completeStreamReportsZeroTruncated() {
        StringBuilder raw = new StringBuilder();
        for (int k = 0; k < 40; k++) {
            raw.append("{\"a\":").append(k).append("}\n");
        }
        for (StreamFormat format : new StreamFormat[] {
                StreamFormat.NEWLINE_DELIMITED, StreamFormat.WHITESPACE_DELIMITED}) {
            for (long window : new long[] {64, 1_000_000}) {
                try (DomParser parser = new DomParser();
                     DomDocumentStream stream = parser.parseMany(
                             raw.toString().getBytes(StandardCharsets.UTF_8), window, format)) {
                    int count = 0;
                    for (DomElement ignored : stream) {
                        count++;
                    }
                    assertEquals(40, count, "format=" + format + " window=" + window);
                    assertEquals(0, stream.truncatedBytes(), "format=" + format + " window=" + window);
                }
            }
        }
    }

    /** A truncated tail is reported exactly. */
    @Test
    void truncatedTailReportedExactly() {
        String raw = "{\"a\":1}\n{\"b\":2}\n{\"c\":";
        try (DomParser parser = new DomParser();
             DomDocumentStream stream = parser.parseMany(raw.getBytes(StandardCharsets.UTF_8), 1_000_000)) {
            int count = 0;
            for (DomElement ignored : stream) {
                count++;
            }
            assertEquals(2, count);
            assertEquals(5, stream.truncatedBytes()); // {"c":
        }
    }

    /**
     * {@code max_depth == 0} must never produce an empty stage-2 stack — and upstream
     * enforces that by rejecting the request, not by silently substituting a depth:
     * the hoisted {@code max_depth == 0} clause of {@code set_max_depth} returns CAPACITY
     * before any allocation, so the fresh parser keeps its no-implementation state, reports
     * DEFAULT_MAX_DEPTH through the null-implementation branch, and its next parse rebuilds
     * at the default depth. The formerly pinned heal-to-zero was this port's divergence.
     */
    @Test
    void zeroMaxDepthIsRejectedNotHealed() {
        try (DomParser parser = new DomParser()) {
            assertEquals(ErrorCode.CAPACITY, parser.allocate(64, 0));
            assertTrue(parser.maxDepth() > 0);
            // Rejected before allocation: nothing was committed, capacity stays fresh.
            assertEquals(0, parser.capacity());
            // A document at the default depth must still parse after the rejection.
            assertTrue(parser.parse("[1,2,[3,4]]").isArray());
        }
    }

    /**
     * A stream consisting only of RS markers must not loop forever: it must advance to the next
     * batch and terminate with an error or EMPTY rather than re-parsing the same window.
     */
    @Test
    void jsonSequenceOnlySeparatorsTerminates() {
        byte[] input = new byte[] {0x1E, 0x1E, 0x1E, 0x1E, 0x1E, 0x1E, 0x1E, 0x1E};
        try (DomParser parser = new DomParser();
             DomDocumentStream stream = parser.parseMany(input, 64, StreamFormat.JSON_SEQUENCE)) {
            int count = 0;
            for (DomElement ignored : stream) {
                count++;
            }
            assertEquals(0, count);
            assertTrue(stream.error() != ErrorCode.SUCCESS || stream.atEnd());
        }
    }
}