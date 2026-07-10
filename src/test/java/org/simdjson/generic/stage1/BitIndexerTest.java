package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Exercises {@link BitIndexer}, the Java port of the C++ {@code bit_indexer} that flattens
 * a 64-bit structural bitmask into a sequence of absolute indexes.
 */
class BitIndexerTest {

    @Test
    void writeZeroBitsWritesNothing() {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment seg = arena.allocate(8 * 4);
            BitIndexer w = new BitIndexer(seg);
            w.write(0, 0);
            assertEquals(0, w.count());
            assertEquals(0, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 0));
        }
    }

    @Test
    void writeSingleStructuralIndex() {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment seg = arena.allocate(8 * 4);
            BitIndexer w = new BitIndexer(seg);
            // bit 4 set => index = 0 + 4
            w.write(0, 1L << 4);
            assertEquals(1, w.count());
            assertEquals(4, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 0));
        }
    }

    @Test
    void writeMultipleIndexesAppendInBitOrder() {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment seg = arena.allocate(8 * 4);
            BitIndexer w = new BitIndexer(seg);
            // bits 1,3,5 => indexes 1,3,5
            w.write(0, (1L << 1) | (1L << 3) | (1L << 5));
            assertEquals(3, w.count());
            assertEquals(1, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 0));
            assertEquals(3, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 4));
            assertEquals(5, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 8));
        }
    }

    @Test
    void writeWritesNextGroupOfFourBeyondValidBits() {
        // Faithful to the C++ write_indexes_stepped<0,24,4>: a group of four indexes is written
        // unconditionally even when there are fewer set bits. With 3 set bits (1,3,5) the fourth
        // write runs trailing_zeroes on the already-cleared word (bits==0) => 0 + 64.
        try (Arena arena = Arena.ofShared()) {
            MemorySegment seg = arena.allocate(8 * 4);
            BitIndexer w = new BitIndexer(seg);
            w.write(0, (1L << 1) | (1L << 3) | (1L << 5));
            assertEquals(3, w.count()); // tail only advances by the valid count
            assertEquals(1, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 0));
            assertEquals(3, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 4));
            assertEquals(5, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 8));
            // The padded fourth slot is written (and later overwritten by the next write or
            // by the [n]=len padding sentinels).
            assertEquals(64, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 12));
        }
    }

    @Test
    void writeAppliesBaseOffsetToEveryIndex() {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment seg = arena.allocate(8 * 4);
            BitIndexer w = new BitIndexer(seg);
            // base 100, bits 0,2 => 100, 102
            w.write(100, (1L << 0) | (1L << 2));
            assertEquals(2, w.count());
            assertEquals(100, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 0));
            assertEquals(102, seg.get(java.lang.foreign.ValueLayout.JAVA_INT, 4));
        }
    }

    @Test
    void consecutiveWritesKeepAppending() {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment seg = arena.allocate(16 * 4);
            BitIndexer w = new BitIndexer(seg);
            w.write(0, 1L << 1);
            w.write(4, 1L << 2);
            assertEquals(2, w.count());
            assertEquals(1, w.readAt(0));
            assertEquals(4 + 2, w.readAt(1));
        }
    }

    @Test
    void writeAtAndReadAtBypassCursor() {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment seg = arena.allocate(8 * 4);
            BitIndexer w = new BitIndexer(seg);
            w.writeAt(2, 42);
            assertEquals(42, w.readAt(2));
            assertEquals(0, w.count());
        }
    }

    @Test
    void arm64ReverseBitsPathMatchesX64TrailingZeroesPath() {
        // The C++ SIMDJSON_PREFER_REVERSE_BITS #if changes only the instruction sequence; both
        // paths must write identical structural indexes (idx + bitpos). Force both and compare.
        try (Arena arena = Arena.ofShared()) {
            long[] masks = {
                1L, 1L << 4, (1L << 1) | (1L << 3) | (1L << 5), 0xFFFFL, 0xAAAAAAAAAAAAAAAAL,
                (1L << 63), 0x8000000000000000L | 0x1L,
                // Denser masks exercise the arm64 groups-of-4-then-2 writer,
                // including the >24-index scalar tail.
                0x1111111111111111L, 0x0F0F0F0F0F0F0F0FL, 0xFFFFFFFFL, 0xFFFFFFFFFFFFFFFFL,
                -1L >>> 32, 0x00FFFFFFFFFFFFFFL
            };
            for (long mask : masks) {
                for (long base : new long[]{0, 37, 1000}) {
                    MemorySegment x64seg = arena.allocate(80 * 4);
                    BitIndexer x64 = new BitIndexer(x64seg, false);
                    x64.write(base, mask);
                    MemorySegment arm = arena.allocate(80 * 4);
                    BitIndexer a64 = new BitIndexer(arm, true);
                    a64.write(base, mask);
                    assertEquals(x64.count(), a64.count(), "count for mask=" + mask);
                    for (int i = 0; i < x64.count(); i++) {
                        assertEquals(x64.readAt(i), a64.readAt(i),
                                "index " + i + " for mask=" + mask + " base=" + base);
                    }
                }
            }
        }
    }
}