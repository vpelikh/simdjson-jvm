package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link FindNextDocumentIndex}, the document-boundary finder used by the
 * streaming stage-1 modes. It builds structural indexes via the SIMD indexer for a known
 * stream, then checks that the boundary finder returns the expected count.
 */
class FindNextDocumentIndexTest {

    private static Result indexOf(String s) {
        DomParserImpl p = new DomParserImpl();
        p.allocate(256, 8);
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        ErrorCode err = p.stage1(MemorySegment.ofArray(bytes), bytes.length, Stage1Mode.REGULAR);
        assertEquals(ErrorCode.SUCCESS, err);
        Result r = new Result();
        r.buf = MemorySegment.ofArray(bytes);
        r.idx = p.structuralIndexes();
        r.n = p.nStructuralIndexes();
        return r;
    }

    private static class Result {
        MemorySegment buf;
        MemorySegment idx;
        int n;
    }

    @Test
    void twoCompleteScalarDocumentsKeepAll() {
        Result r = indexOf("1 2");
        int result = FindNextDocumentIndex.findNextDocumentIndex(r.buf, r.idx, r.n);
        assertEquals(r.n, result);
    }

    @Test
    void completeThenIncompleteDocumentTruncates() {
        // `{"a":1}{` : first doc complete, second doc starts but is incomplete.
        Result r = indexOf("{\"a\":1}{");
        int result = FindNextDocumentIndex.findNextDocumentIndex(r.buf, r.idx, r.n);
        // The result keeps only the complete first document; the trailing incomplete '{' is dropped.
        assert result < r.n;
        // First doc's structurals: { " : } (plus the scalar 1) = at least 5 kept.
        assert result >= 5;
    }

    /**
     * A comma-delimited partial batch must store its next-batch boundary at the slot equal to the
     * <em>final</em> {@link FindNextDocumentIndex#findNextDocumentIndex} result, not the raw
     * {@code keep_count}. This is the subtle C++ ordering the refactor preserves.
     *
     * <p>Input: {@code [1,2],[3} (a complete {@code [1,2]} followed by an incomplete {@code [3}).
     * REGULAR structural indexes are {@code [0,2,4,5,6,7]} ({@code [} {@code ,} {@code ]}
     * {@code ,} {@code [} {@code 3}).
     */
    @Test
    void commaDelimitedPartialBoundaryWrittenAtFinalCount() {
        byte[] buf = "[1,2],[3".getBytes(StandardCharsets.UTF_8);
        // Slot n holds the EOF sentinel (len) that stage 1 plants past the last index; the filter
        // reads it there and restores it past the compacted end.
        MemorySegment idx = intSegment(new int[]{0, 2, 4, 5, 6, 7, buf.length});
        int n = 6;
        int len = buf.length;

        int result = FindNextDocumentIndex.filterCommaDelimited(
                MemorySegment.ofArray(buf), idx, n, len, false);

        // Root comma at index 5 removed; structurals kept: `[`(0) `,`(2) `]`(4) `[`(6) `3`(7).
        // findNextDocumentIndex on those 5 returns 3 (only `[1,2]` is complete), so the boundary
        // must be stored at slot 3 (= lastRootCommaPos + 1 = 6), matching the C++ caller.
        assertEquals(3, result);
        assertEquals(6, readAt(idx, result));
    }

    /**
     * A partial JSON-sequence batch (RFC 7464) must store the next-batch boundary at the returned
     * count slot, equal to {@code lastRsPos}. The function returns {@code keep_count} directly
     * (no {@code find_next_document_index} call), matching C++.
     *
     * <p>Input is a scalar stream {@code \x1E1 \x1E2 \x1E3 \x1E17} with RS positions
     * {@code [0,3,6,9]}. The function adds scalar starts, so {@code keep_count} is 3 and the
     * boundary is the last RS position, {@code 9}.
     */
    @Test
    void jsonSequencePartialBoundaryWrittenAtCountSlot() {
        byte[] buf = new byte[]{0x1E, '1', ' ', 0x1E, '2', ' ', 0x1E, '3', ' ', 0x1E};
        int len = buf.length;
        // RS positions as a JSON-sequence scanner would emit them (scalar starts follow).
        // Slot n holds the EOF sentinel (len) planted by stage 1 past the last index.
        MemorySegment idx = intSegment(new int[]{0, 3, 6, 9, len});
        int n = 4;

        int result = FindNextDocumentIndex.findNextDocumentIndexJsonSequence(
                MemorySegment.ofArray(buf), idx, n, len, false);

        assertEquals(3, result);
        // keep_count = last structural index < lastRsPos(9); boundary written at slot `result`.
        assertEquals(9, readAt(idx, result));
    }

    /**
     * The RS-only EMPTY case must expose its resume offset at {@code structuralIndexes[0]} (the
     * slot the caller reads for an EMPTY batch), matching the C++ caller assigning
     * {@code parser.structural_indexes[0] = next_batch_start}.
     *
     * <p>Input {@code \x1E \x1E} has only RS markers and no JSON value, so {@code writeIdx == 0} and
     * the function returns 0. The resume offset must be the last RS position, {@code 1}.
     */
    @Test
    void jsonSequenceOnlyRsWritesResumeOffsetToSlotZero() {
        byte[] buf = new byte[]{0x1E, 0x1E};
        int len = buf.length;
        // Slot n holds the EOF sentinel (len) planted by stage 1 past the last index.
        MemorySegment idx = intSegment(new int[]{0, 1, len});
        int n = 2;

        int result = FindNextDocumentIndex.findNextDocumentIndexJsonSequence(
                MemorySegment.ofArray(buf), idx, n, len, false);

        assertEquals(0, result);
        assertEquals(1, readAt(idx, 0));
    }

    /**
     * The comma-delimited EMPTY case (no complete document) must expose its resume offset at
     * {@code structuralIndexes[0]}. Input {@code ,{@code : a leading root comma followed by an
     * incomplete {@code '{'}, so the only kept structural sits at/after the comma (keepCount==0).
     * The resume offset is the byte after the root comma, {@code 1}.
     */
    @Test
    void commaDelimitedNoCompleteDocumentWritesResumeOffsetToSlotZero() {
        // Structural indexes: ','(0) is a root comma (depth 0); '{'(1) opens a container.
        byte[] buf = ",{".getBytes(StandardCharsets.UTF_8);
        int len = buf.length;
        MemorySegment idx = intSegment(new int[]{0, 1, 0, 0});
        int n = 2;

        int result = FindNextDocumentIndex.filterCommaDelimited(
                MemorySegment.ofArray(buf), idx, n, len, false);

        assertEquals(0, result);
        assertEquals(1, readAt(idx, 0));
    }

    /** Build an int-array segment over the given structural indexes (writable up to its length). */
    private static MemorySegment intSegment(int[] values) {
        return MemorySegment.ofArray(values);
    }

    private static int readAt(MemorySegment seg, int i) {
        return seg.get(ValueLayout.JAVA_INT, (long) i * 4);
    }
}