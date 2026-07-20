package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}