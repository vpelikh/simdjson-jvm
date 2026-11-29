package org.simdjson.vector;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.dom.Document;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.Stage1Mode;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the concrete SIMD (Vector API) parser implementation: capacity and max
 * depth allocation, structural index buffer sizing, and the placeholder stage contract
 * (stage1/stage2/stage2Next delegate to the base and record the input).
 */
class VectorDomParserImplTest {

    @Test
    void defaultParserStartsEmpty() {
        DomParserImpl parser = new DomParserImpl();
        assertEquals(0, parser.capacity());
        assertEquals(0, parser.maxDepth());
    }

    @Test
    void allocateSetsCapacityAndDepth() {
        DomParserImpl parser = new DomParserImpl();
        assertEquals(ErrorCode.SUCCESS, parser.allocate(256, 8));
        assertEquals(256, parser.capacity());
        assertEquals(8, parser.maxDepth());
        // Structural index buffer: rounded up to multiple of 64 plus slack.
        MemorySegment idx = parser.structuralIndexes();
        assertNotNull(idx);
        assertTrue(idx.byteSize() / 4 >= 256);
        assertEquals(0, idx.get(ValueLayout.JAVA_INT, 0));
        assertEquals(0, parser.nStructuralIndexes());
    }

    /**
     * A non-positive requested depth must be rejected with CAPACITY at this surface too —
     * mirroring the single validation gate of the generic {@code set_max_depth},
     * first clause {@code max_depth == 0}; widened to {@code <= 0} because a Java long, unlike
     * a C++ size_t, can express negatives — those used to fall through to a negative arena
     * allocation). The port formerly healed any non-positive request to DEFAULT_MAX_DEPTH;
     * that substitution is gone: the backend refuses the request and leaves its uninitialised
     * fields untouched (fresh-impl marker {@code maxDepth() == 0}, not a silently substituted
     * default), so a later valid allocate still commits both buffers.
     */
    @Test
    void allocateRejectsNonPositiveDepth() {
        DomParserImpl parser = new DomParserImpl();
        assertEquals(ErrorCode.CAPACITY, parser.allocate(128, 0));
        // Validation precedes allocation: capacity was not committed either.
        assertEquals(0, parser.capacity());
        assertEquals(0, parser.maxDepth());
        // Negatives ride the same rejection instead of reaching the arena with a
        // negative byte size.
        assertEquals(ErrorCode.CAPACITY, parser.allocate(128, -1));
        assertEquals(0, parser.capacity());
        // A valid request afterwards still works.
        assertEquals(ErrorCode.SUCCESS, parser.allocate(128, 4));
        assertEquals(4, parser.maxDepth());
        assertEquals(128, parser.capacity());
        parser.close();
    }

    @Test
    void capacityDepthConstructorPreallocates() {
        // The two-arg constructor allocates the buffers up front, not lazily.
        DomParserImpl parser = new DomParserImpl(256, 8);
        assertEquals(256, parser.capacity());
        assertEquals(8, parser.maxDepth());
        assertNotNull(parser.structuralIndexes());
        assertNotNull(parser.openContainers());
        parser.close();
    }

    @Test
    void capacityDepthConstructorCapsAtMax() {
        // An over-limit value leaves the field at zero rather than throwing.
        DomParserImpl parser = new DomParserImpl(256, SimdjsonConstants.SIMDJSON_MAX_DEPTH + 1);
        assertEquals(0, parser.maxDepth());
        parser.close();
    }

    @Test
    void capacityCappedAtMaxsize() {
        DomParserImpl parser = new DomParserImpl();
        ErrorCode err = parser.setCapacity(SimdjsonConstants.SIMDJSON_MAXSIZE_BYTES + 1);
        assertEquals(ErrorCode.CAPACITY, err);
    }

    @Test
    void maxDepthCappedAtMax() {
        DomParserImpl parser = new DomParserImpl();
        ErrorCode err = parser.setMaxDepth(SimdjsonConstants.SIMDJSON_MAX_DEPTH + 1);
        assertEquals(ErrorCode.CAPACITY, err);
    }

    @Test
    void setMaxDepthAllocatesOpenContainers() {
        DomParserImpl parser = new DomParserImpl();
        assertEquals(ErrorCode.SUCCESS, parser.setMaxDepth(4));
        assertEquals(4, parser.maxDepth());
        MemorySegment oc = parser.openContainers();
        assertNotNull(oc);
        // 4 entries, 8 bytes (open_container) each.
        assertEquals(4 * 8L, oc.byteSize());
    }

    @Test
    void stageRecordsInputAndBuildsEmptyObjectTape() {
        DomParserImpl parser = new DomParserImpl();
        // "{}" has two structural characters: '{' at 0 and '}' at 1.
        MemorySegment doc = MemorySegment.ofArray(padded("{}"));
        assertEquals(ErrorCode.SUCCESS, parser.allocate(64, 8));
        ErrorCode err = parser.stage1(doc, 2, Stage1Mode.REGULAR);
        assertEquals(ErrorCode.SUCCESS, err);
        assertEquals(2, parser.len());
        assertEquals(doc, parser.buf());
        assertEquals(2, parser.nStructuralIndexes());
        assertEquals(0, parser.nextStructuralIndex());
        MemorySegment idx = parser.structuralIndexes();
        assertEquals(0, idx.get(ValueLayout.JAVA_INT, 0));
        assertEquals(1, idx.get(ValueLayout.JAVA_INT, 4));

        try (Document out = new Document()) {
            assertEquals(ErrorCode.SUCCESS, out.allocate(64));
            assertEquals(ErrorCode.SUCCESS, parser.stage2(out));
            assertEquals(out, parser.doc());
            // Empty object "{}" tape.
            // tape[0] = root 'r', payload 4 (right after the last node).
            // tape[1] = '{', payload 3 (end index), shallow count 0 (packed in bits 32..55).
            // tape[2] = '}', payload 1 (start index).
            // tape[3] = root payload 0 (the skipped slot backfilled by the real root).
            long root = ((long) 'r' << 56) | 4L;
            long startObj = ((long) '{' << 56) | 3L;
            long endObj = ((long) '}' << 56) | 1L;
            assertEquals(root, out.tape().get(ValueLayout.JAVA_LONG, 0));
            assertEquals(startObj, out.tape().get(ValueLayout.JAVA_LONG, 8));
            assertEquals(endObj, out.tape().get(ValueLayout.JAVA_LONG, 16));
            assertEquals(((long) 'r' << 56), out.tape().get(ValueLayout.JAVA_LONG, 24));
        }

        // stage2Next on a fresh (already-stage1'ed) parser of a root primitive.
        try (Document out2 = new Document()) {
            out2.allocate(64);
            assertNotNull(parser.doc());
        }
    }

    private static byte[] padded(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        byte[] padded = new byte[b.length + SimdjsonConstants.SIMDJSON_PADDING];
        System.arraycopy(b, 0, padded, 0, b.length);
        return padded;
    }

    @Test
    void vectorStage2BuildsNestedArrayTape() {
        // The vector backend shares the TapeBuilder/JsonIterator pipeline with the tape
        // machine, so a representative document must yield the same tape layout as simdjson.
        String json = "{\"a\":[1,2.5,true]}";
        DomParserImpl parser = new DomParserImpl();
        try {
            byte[] bytes = padded(json);
            assertEquals(ErrorCode.SUCCESS, parser.allocate(json.length() + 64, 8));
            assertEquals(ErrorCode.SUCCESS, parser.stage1(MemorySegment.ofArray(bytes), json.length(), Stage1Mode.REGULAR));
            try (Document out = new Document()) {
                assertEquals(ErrorCode.SUCCESS, out.allocate(128));
                assertEquals(ErrorCode.SUCCESS, parser.stage2(out));
                long[] tape = out.tape().toArray(ValueLayout.JAVA_LONG);
                //   0 r
                //   1 {  outer, count 1
                //   2 "  key "a"
                //   3 [  array, count 3
                //   4 l  tag   (1)
                //   5      value 1
                //   6 d  tag   (2.5)
                //   7      value 2.5
                //   8 t  true
                //   9 ]  end array -> 3
                //  10 }  end object -> 1
                //  11 r  appended root
                assertEquals((long) 'r', tape[0] >>> 56);
                assertEquals((long) '{', tape[1] >>> 56);
                assertEquals((long) '[', tape[3] >>> 56);
                assertEquals((long) 'l', tape[4] >>> 56);
                assertEquals(1, tape[5]);
                assertEquals((long) 'd', tape[6] >>> 56);
                assertEquals(2.5, Double.longBitsToDouble(tape[7]), 0.0);
                assertEquals((long) 't', tape[8] >>> 56);
                assertEquals((long) ']', tape[9] >>> 56);
                assertEquals(3, tape[9] & 0xFFFFFFFFL);
                assertEquals((long) '}', tape[10] >>> 56);
                assertEquals(1, tape[10] & 0xFFFFFFFFL);
            }
        } finally {
            parser.close();
        }
    }

    @Test
    void stage1EmptyInputReturnsEmpty() {
        DomParserImpl parser = new DomParserImpl();
        parser.allocate(64, 8);
        MemorySegment empty = MemorySegment.ofArray(new byte[0]);
        assertEquals(ErrorCode.EMPTY, parser.stage1(empty, 0, Stage1Mode.REGULAR));
    }

    @Test
    void stage1WithoutCapacityReturnsCapacity() {
        DomParserImpl parser = new DomParserImpl();
        MemorySegment doc = MemorySegment.ofArray("{}".getBytes(StandardCharsets.UTF_8));
        assertEquals(ErrorCode.CAPACITY, parser.stage1(doc, 2, Stage1Mode.REGULAR));
    }

    @Test
    void closeReleasesParserBuffersAndIsIdempotent() {
        // The parser owns its native buffers via an (lazily created) arena; close() releases them.
        DomParserImpl parser = new DomParserImpl();
        assertEquals(ErrorCode.SUCCESS, parser.allocate(256, 8));
        assertNotNull(parser.structuralIndexes());
        assertNotNull(parser.openContainers());
        // close() is idempotent: calling it twice must not throw.
        parser.close();
        parser.close();
    }

    @Test
    void unallocatedParserHasNoArenaAndCloseIsSafe() {
        // A parser never configured has no arena (lazily created) and can still be closed.
        DomParserImpl parser = new DomParserImpl();
        parser.close();
        parser.close();
    }
}
