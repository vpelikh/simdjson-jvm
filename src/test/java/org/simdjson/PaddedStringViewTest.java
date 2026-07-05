package org.simdjson;

import org.junit.jupiter.api.Test;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.MemorySegment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaddedStringViewTest {

    private static final int PADDING = SimdjsonConstants.SIMDJSON_PADDING;

    private static PaddedStringView ofContent(String content) {
        byte[] bytes = content.getBytes();
        byte[] padded = new byte[bytes.length + PADDING];
        System.arraycopy(bytes, 0, padded, 0, bytes.length);
        return new PaddedStringView(MemorySegment.ofArray(padded), bytes.length, padded.length);
    }

    @Test
    void capacityPaddingAndLength() {
        PaddedStringView view = ofContent("null");
        assertEquals(4, view.length());
        assertEquals(4 + PADDING, view.capacity());
        assertEquals(PADDING, view.padding());
    }

    @Test
    void hasSufficientPaddingWhenExactPadding() {
        assertTrue(ofContent("abc").hasSufficientPadding());
    }

    @Test
    void hasSufficientPaddingWithWhitespaceTrailing() {
        // padding() = 4 < SIMDJSON_PADDING, but the last 60 content bytes are
        // whitespace, which counts toward the missing padding per the C++
        // has_sufficient_padding() logic.
        byte[] padded = new byte[68];
        byte[] content = "abcd".getBytes();
        System.arraycopy(content, 0, padded, 0, 4);
        java.util.Arrays.fill(padded, 4, 64, (byte) ' ');
        PaddedStringView view = new PaddedStringView(MemorySegment.ofArray(padded), 64, 68);
        assertTrue(view.hasSufficientPadding());
    }

    @Test
    void removeUtf8BomStripsPrefix() {
        PaddedStringView view = ofContent("\uFEFF{\"a\":1}");
        assertTrue(view.removeUtf8Bom());
        assertEquals("{\"a\":1}", view.asString());
        assertEquals(3, view.origin());
        assertEquals(7, view.length());
    }

    @Test
    void removeUtf8BomNoopWithoutBom() {
        PaddedStringView view = ofContent("{\"a\":1}");
        assertFalse(view.removeUtf8Bom());
        assertEquals("{\"a\":1}", view.asString());
    }

    @Test
    void sliceAtSplitsNdjsonIntoDocuments() {
        PaddedStringView stream = ofContent("{\"a\":1}\n{\"b\":2}\n{\"c\":3}\n");
        // A boundary is snapped to the next delimiter past the block edge, so a
        // document is never split even when several fit within one block.
        assertEquals("{\"a\":1}\n{\"b\":2}\n", stream.sliceAt((byte) '\n', 10, 0).asString());
        assertEquals("{\"c\":3}\n", stream.sliceAt((byte) '\n', 10, 1).asString());
        assertEquals("", stream.sliceAt((byte) '\n', 10, 2).asString());
        assertEquals("", stream.sliceAt((byte) '\n', 10, 3).asString());
    }

    @Test
    void sliceAtHandlesOutOfRangeAndZeroBlockSize() {
        PaddedStringView stream = ofContent("a\nb\nc\n");
        assertEquals(0, stream.sliceAt((byte) '\n', 0, 0).length());
        assertEquals(0, stream.sliceAt((byte) '\n', -1, 0).length());
        assertEquals(0, stream.sliceAt((byte) '\n', 2, 5).length());
        assertEquals(0, stream.sliceAt((byte) '\n', 2, -1).length());
    }
}