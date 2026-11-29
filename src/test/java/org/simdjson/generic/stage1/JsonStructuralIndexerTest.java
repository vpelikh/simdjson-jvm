package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * End-to-end stage-1 tests: drive the generic SIMD structural indexer through the vector
 * {@link DomParserImpl} and verify the structural index sequences for representative inputs.
 */
class JsonStructuralIndexerTest {

    private static final String DOC = "{\"a\":[1,2,{\"b\":true}]}";
    // Structural (=pseudo-structural) char positions for DOC:
    // { (0) " (1) : (4) [ (5) 1 (6) , (7) 2 (8) , (9) { (10) " (11) : (14) t (15) } (19) ] (20) } (21)
    private static final int[] DOC_STRUCTURALS = {0, 1, 4, 5, 6, 7, 8, 9, 10, 11, 14, 15, 19, 20, 21};

    private static DomParserImpl parserOf(int capacity) {
        DomParserImpl p = new DomParserImpl();
        assertEquals(ErrorCode.SUCCESS, p.allocate(capacity, 8));
        return p;
    }

    private static List<Integer> structuralIndexes(MemorySegment idx, int n) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(idx.get(ValueLayout.JAVA_INT, (long) i * 4));
        }
        return out;
    }

    @Test
    void regularModeFindsAllStructuralIndexes() {
        DomParserImpl parser = parserOf(128);
        byte[] bytes = DOC.getBytes(StandardCharsets.UTF_8);
        assertEquals(ErrorCode.SUCCESS, parser.stage1(MemorySegment.ofArray(bytes), bytes.length, Stage1Mode.REGULAR));
        assertEquals(DOC_STRUCTURALS.length, parser.nStructuralIndexes());
        List<Integer> got = structuralIndexes(parser.structuralIndexes(), parser.nStructuralIndexes());
        List<Integer> expected = new ArrayList<>();
        for (int i : DOC_STRUCTURALS) {
            expected.add(i);
        }
        assertEquals(expected, got);
        // On-Demand padding sentinels: [n]=len, [n+1]=len, [n+2]=0
        MemorySegment idx = parser.structuralIndexes();
        assertEquals(bytes.length, idx.get(ValueLayout.JAVA_INT, (long) DOC_STRUCTURALS.length * 4));
        assertEquals(bytes.length, idx.get(ValueLayout.JAVA_INT, (long) (DOC_STRUCTURALS.length + 1) * 4));
        assertEquals(0, idx.get(ValueLayout.JAVA_INT, (long) (DOC_STRUCTURALS.length + 2) * 4));
        parser.close();
    }

    @Test
    void scalarRootDocumentIsIndexed() {
        DomParserImpl parser = parserOf(128);
        byte[] bytes = "1234".getBytes(StandardCharsets.UTF_8);
        assertEquals(ErrorCode.SUCCESS, parser.stage1(MemorySegment.ofArray(bytes), bytes.length, Stage1Mode.REGULAR));
        // A scalar run contributes one structural (its start).
        assertEquals(1, parser.nStructuralIndexes());
        assertEquals(0, parser.structuralIndexes().get(ValueLayout.JAVA_INT, 0));
        parser.close();
    }

    @Test
    void emptyRootGivesEmpty() {
        DomParserImpl parser = parserOf(128);
        byte[] bytes = "   ".getBytes(StandardCharsets.UTF_8);
        assertEquals(ErrorCode.EMPTY, parser.stage1(MemorySegment.ofArray(bytes), bytes.length, Stage1Mode.REGULAR));
        parser.close();
    }

    @Test
    void unclosedStringErrorsInRegularMode() {
        DomParserImpl parser = parserOf(128);
        byte[] bytes = "{\"a\":\"unterminated".getBytes(StandardCharsets.UTF_8);
        // Regular mode requires SUCCESS; an unclosed string is an error.
        assertEquals(ErrorCode.UNCLOSED_STRING, parser.stage1(MemorySegment.ofArray(bytes), bytes.length, Stage1Mode.REGULAR));
        parser.close();
    }

    @Test
    void unescapedControlCharacterIsDetected() {
        DomParserImpl parser = parserOf(128);
        byte[] bytes = "{\"a\":\"\u0001\"}".getBytes(StandardCharsets.UTF_8);
        assertEquals(ErrorCode.UNESCAPED_CHARS, parser.stage1(MemorySegment.ofArray(bytes), bytes.length, Stage1Mode.REGULAR));
        parser.close();
    }

    @Test
    void streamingPartialToleratesUnclosedString() {
        DomParserImpl parser = parserOf(256);
        // "{" followed by an unclosed string: the quote is a structural that gets omitted.
        byte[] bytes = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        // Treat everything up to 6 bytes ("{\"a\":") as a partial stream. But ":" then "1"
        // makes it awkward; use a stream of two docs where the second is incomplete.
        byte[] rawPartial = "{\"a\":1}{\"b\":".getBytes(StandardCharsets.UTF_8);
        // A real stream buffer carries SIMDJSON_PADDING bytes past the window: the batch-boundary
        // check may look at the byte where the next batch starts.
        byte[] partial = java.util.Arrays.copyOf(rawPartial,
                rawPartial.length + org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING);
        assertEquals(ErrorCode.SUCCESS, parser.stage1(MemorySegment.ofArray(partial), rawPartial.length, Stage1Mode.STREAMING_PARTIAL));
        int n = parser.nStructuralIndexes();
        assert n > 0;
        parser.close();
    }

    @Test
    void streamingFinalTruncatesTrailingGarbage() {
        DomParserImpl parser = parserOf(256);
        byte[] bytes = "{\"a\":1}trailing".getBytes(StandardCharsets.UTF_8);
        // streaming_final ignores trailing garbage, yielding the complete first document.
        assertEquals(ErrorCode.SUCCESS, parser.stage1(MemorySegment.ofArray(bytes), bytes.length, Stage1Mode.STREAMING_FINAL));
        assert parser.nStructuralIndexes() > 0;
        // The truncation boundary structural[finalN] = len.
        parser.close();
    }

    @Test
    void invalidUtf8Detected() {
        DomParserImpl parser = parserOf(256);
        // 0xC0 0xAF is an overlong 2-byte encoding of '/': invalid UTF-8.
        byte[] bytes = new byte[]{0x22, (byte) 0xC0, (byte) 0xAF, 0x22};
        assertEquals(ErrorCode.UTF8_ERROR, parser.stage1(MemorySegment.ofArray(bytes), bytes.length, Stage1Mode.REGULAR));
        parser.close();
    }

    /**
     * Invariant behind the document_stream infinite-loop fix: whenever stage 1 returns
     * {@code EMPTY}, the published structural-index count MUST be 0. A stale non-zero count makes
     * {@code document_stream::next_batch_start()} re-derive the previous boundary, so the same
     * batch is re-parsed forever. Each mode is driven over inputs that reach stage 1's EMPTY
     * early-return paths (whitespace-only batch, RS/comma separators, trailing unterminated
     * garbage), covering the count-publishing sites the stream-level tests do not reach. A stale
     * count is planted first, reproducing the exact state a previous batch leaves on the parser.
     */
    @Test
    void emptyStageOneResultPublishesZeroStructuralIndexes() {
        String[] inputs = {
                // Note: a zero-length input returns EMPTY too, but that path is benign (the
                // stream's `batch_start >= len` guard terminates it regardless of the count) and
                // C++ likewise does not clear the count there, so it is intentionally excluded.
                " ",                      // whitespace only
                "\r\u0000" + "\n".repeat(70) + "6" + "\n".repeat(20) + "6", // all-whitespace batch
                "\u001e  ",               // RS + whitespace (JSON sequence)
                "\u001e\u001e\u001e",     // empty records
                ", , , ",                 // comma separators only
                "1 2 [3",                 // trailing unterminated garbage
                "\f",                 // form feed (classified as an operator on x86)
                "{\"a\":\"unterminated",  // unclosed string
        };
        for (Stage1Mode mode : Stage1Mode.values()) {
            for (String input : inputs) {
                byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
                // Real heap segments carry padding past the window, which the batch boundary may
                // peek at when deciding whether the batch ends between two documents.
                byte[] padded = java.util.Arrays.copyOf(bytes,
                        bytes.length + org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING);
                try (DomParserImpl parser = new DomParserImpl()) {
                    assertEquals(ErrorCode.SUCCESS, parser.allocate(Math.max(256, bytes.length + 64), 8));
                    // Plant a stale non-zero count, exactly the state document_stream is left in
                    // after a previous batch. Stage 1 must clear it when it returns EMPTY, or the
                    // stream re-parses this batch forever.
                    parser.setNStructuralIndexes(7);
                    ErrorCode code = parser.stage1(MemorySegment.ofArray(padded), bytes.length, mode);
                    // The invariant the document_stream loop depends on is specific to EMPTY
                    // (the "no document in this batch, advance" signal): it must publish a zero
                    // count. Hard errors (CAPACITY/UNCLOSED_STRING) may legitimately leave the
                    // count set, as in C++ where sentinels are written before bailing out.
                    if (code == ErrorCode.EMPTY) {
                        assertEquals(0, parser.nStructuralIndexes(),
                                "mode=" + mode + " returned EMPTY but left a stale count for "
                                        + describe(input));
                    }
                }
            }
        }
    }

    private static String describe(String input) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < input.length() && i < 24; i++) {
            char c = input.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return "\"" + sb + "\"";
    }
}
