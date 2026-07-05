package org.simdjson.internal;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OpenContainerTest {

    private static MemorySegment buffer(int depth) {
        // Aligned int access (ValueLayout.JAVA_INT) requires a native segment, a heap
        // byte[] cannot guarantee 4-byte base alignment.
        MemorySegment seg = java.lang.foreign.Arena.ofAuto().allocate((depth + 1) * OpenContainer.BYTE_SIZE);
        for (int i = 0; i <= depth; i++) {
            OpenContainer.tapeIndex(seg, i, 0);
            OpenContainer.count(seg, i, 0);
        }
        return seg;
    }

    @Test
    void byteSizeIsEight() {
        // sizeof(open_container) == 64/8 == 8 bytes.
        assertEquals(8L, OpenContainer.BYTE_SIZE);
    }

    @Test
    void offsetOfScalesByEightPerDepth() {
        assertEquals(0L, OpenContainer.offsetOf(0));
        assertEquals(8L, OpenContainer.offsetOf(1));
        assertEquals(16L, OpenContainer.offsetOf(2));
    }

    @Test
    void holdsTapeIndexAndCount() {
        MemorySegment seg = buffer(0);
        OpenContainer.tapeIndex(seg, 0, 12345);
        OpenContainer.count(seg, 0, 678);
        assertEquals(12345, OpenContainer.tapeIndex(seg, 0));
        assertEquals(678, OpenContainer.count(seg, 0));
    }

    @Test
    void unsignedViewsMatchTheCppUint32Bits() {
        MemorySegment seg = buffer(0);
        OpenContainer.tapeIndex(seg, 0, 7);
        OpenContainer.count(seg, 0, 0xFFFFFFFF);
        // tape_index is a uint32_t; 7 reads back unsigned as 7.
        assertEquals(7L, OpenContainer.unsignedTapeIndex(seg, 0));
        // count is a uint32_t; 0xFFFFFFFF reads back unsigned as 4294967295.
        assertEquals(0xFFFFFFFFL, OpenContainer.unsignedCount(seg, 0));
        // The raw int field view keeps the same bit pattern.
        assertEquals(-1, OpenContainer.count(seg, 0));
    }

    @Test
    void maxValuesRoundTrip() {
        MemorySegment seg = buffer(0);
        OpenContainer.tapeIndex(seg, 0, 0xFFFFFFFF);
        OpenContainer.count(seg, 0, 0xFFFFFFFF);
        assertEquals(0xFFFFFFFFL, OpenContainer.unsignedTapeIndex(seg, 0));
        assertEquals(0xFFFFFFFFL, OpenContainer.unsignedCount(seg, 0));
    }

    @Test
    void settersMirrorCppOpenContainerAssignment() {
        // Mirrors simdjson's start_container / end_container:
        //   open_containers[depth].tape_index = ...; open_containers[depth].count = ...;
        MemorySegment seg = buffer(0);
        OpenContainer.tapeIndex(seg, 0, 12345);
        OpenContainer.count(seg, 0, 678);
        assertEquals(12345, OpenContainer.tapeIndex(seg, 0));
        assertEquals(678, OpenContainer.count(seg, 0));
        assertEquals(12345, seg.get(ValueLayout.JAVA_INT, 0));
        assertEquals(678, seg.get(ValueLayout.JAVA_INT, 4));
    }

    @Test
    void viewsAcrossContiguousArrayOfContainers() {
        // Mirrors C++ open_container[]: several 8-byte containers back to back in one buffer.
        MemorySegment buffer = java.lang.foreign.Arena.ofAuto().allocate(8 * 3);
        OpenContainer.tapeIndex(buffer, 0, 100);
        OpenContainer.count(buffer, 0, 1);
        OpenContainer.tapeIndex(buffer, 1, 200);
        OpenContainer.count(buffer, 1, 2);
        OpenContainer.tapeIndex(buffer, 2, 300);
        OpenContainer.count(buffer, 2, 3);

        assertEquals(100, OpenContainer.tapeIndex(buffer, 0));
        assertEquals(1, OpenContainer.count(buffer, 0));
        assertEquals(200, OpenContainer.tapeIndex(buffer, 1));
        assertEquals(2, OpenContainer.count(buffer, 1));
        assertEquals(300, OpenContainer.tapeIndex(buffer, 2));
        assertEquals(3, OpenContainer.count(buffer, 2));
    }
}