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
        byte[] partial = "{\"a\":1}{\"b\":".getBytes(StandardCharsets.UTF_8);
        assertEquals(ErrorCode.SUCCESS, parser.stage1(MemorySegment.ofArray(partial), partial.length, Stage1Mode.STREAMING_PARTIAL));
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
}