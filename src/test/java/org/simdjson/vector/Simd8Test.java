package org.simdjson.vector;

import org.junit.jupiter.api.Test;

import jdk.incubator.vector.ByteVector;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the static {@link Simd8} byte helpers over the Vector API: the ops used by the
 * stage-1/stage-2 kernels (splat/load, bitwise, equality, unsigned comparisons, shifts,
 * saturating add/sub, bitmasks, and {@code lookup16}).
 *
 * <p>These tests assert per-lane semantics against unsigned byte values and the
 * 0xFF/0x00 mask conventions, matching the C++ {@code simd8<uint8_t>} contract. Lanes are
 * read back by {@link Simd8#store(ByteVector, MemorySegment, long)}.
 */
class Simd8Test {

    private static int lane(ByteVector v, int i) {
        MemorySegment out = MemorySegment.ofArray(new byte[Simd8.SIZE]);
        Simd8.store(v, out, 0);
        return out.get(ValueLayout.JAVA_BYTE, i) & 0xFF;
    }

    /**
     * The all-lanes-set bitmask, i.e. {@code (1 << Simd8.SIZE) - 1}. {@code Simd8.SIZE} is the
     * preferred species length, which is 16 on ARM (NEON) but 32 on x86 (AVX2) and 64 with
     * AVX-512, so the arithmetic must be in {@code long} and special-case the full-width value
     * (a shift by 64 is undefined and the 32-bit case overflows a narrow {@code int}).
     */
    private static long allLanesMask() {
        return Simd8.SIZE >= 64 ? -1L : (1L << Simd8.SIZE) - 1;
    }

    @Test
    void splatAndZero() {
        ByteVector ones = Simd8.splat(0xFF);
        assertTrue(Simd8.allBitsSet(ones));
        ByteVector zero = Simd8.zero();
        assertTrue(Simd8.bitsNotSetAnywhere(zero));
        assertEquals(0xFF, lane(ones, 0));
        assertEquals(0x00, lane(zero, 0));
    }

    @Test
    void loadStoreRoundTrip() {
        byte[] data = new byte[Simd8.SIZE];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i & 0xFF);
        }
        MemorySegment seg = MemorySegment.ofArray(data);
        ByteVector v = Simd8.load(seg, 0);
        for (int i = 0; i < Simd8.SIZE; i++) {
            assertEquals(data[i] & 0xFF, lane(v, i));
        }
    }

    @Test
    void bitwiseAndOrXorAndNot() {
        ByteVector a = Simd8.splat(0b1100);
        ByteVector b = Simd8.splat(0b1010);
        assertEquals(0b1110, lane(Simd8.or(a, b), 0));
        assertEquals(0b0110, lane(Simd8.xor(a, b), 0));
        assertEquals(0b0100, lane(Simd8.andNot(a, b), 0));
        // a & b = 0b1000.
        ByteVector c = Simd8.and(Simd8.splat(0b1100), Simd8.splat(0b1010));
        assertEquals(0b1000, lane(c, 0));
    }

    @Test
    void equalityMaskUsesFfLanes() {
        ByteVector v = Simd8.splat(42);
        assertEquals(0xFF, lane(Simd8.eq(v, Simd8.splat(42)), 0));
        assertEquals(0x00, lane(Simd8.eq(v, Simd8.splat(43)), 0));
    }

    @Test
    void unsignedSaturatingAddSub() {
        // 200 + 100 saturates to 255 (unsigned).
        assertEquals(0xFF, lane(Simd8.saturatingAdd(Simd8.splat(200), Simd8.splat(100)), 0));
        // 100 - 200 saturates to 0 (unsigned).
        assertEquals(0x00, lane(Simd8.saturatingSub(Simd8.splat(100), Simd8.splat(200)), 0));
        // 200 - 100 = 100.
        assertEquals(100, lane(Simd8.saturatingSub(Simd8.splat(200), Simd8.splat(100)), 0));
    }

    @Test
    void unsignedGtBits() {
        // gt_bits(a,b) = saturated(a-b): nonzero iff a > b.
        assertTrue(lane(Simd8.gtBits(Simd8.splat(200), Simd8.splat(100)), 0) != 0);
        assertEquals(0x00, lane(Simd8.gtBits(Simd8.splat(100), Simd8.splat(200)), 0));
        assertEquals(0x00, lane(Simd8.gtBits(Simd8.splat(100), Simd8.splat(100)), 0));
    }

    @Test
    void shifts() {
        assertEquals(0x80, lane(Simd8.shl(Simd8.splat(1), 7), 0));
        assertEquals(0x00, lane(Simd8.shl(Simd8.splat(0x80), 1), 0)); // overflow masked
        assertEquals(0x0F, lane(Simd8.shr(Simd8.splat(0xFF), 4), 0));
    }

    @Test
    void bitmaskOps() {
        ByteVector v = Simd8.splat(0x80);
        assertTrue(Simd8.anyBitSet(v));
        assertEquals(0xFF, lane(Simd8.anyBitSetResult(v), 0));
        // compareToBitmask: differs from zero everywhere (bit mask all ones).
        ByteVector zero = Simd8.zero();
        long mask = Simd8.compareToBitmask(v, zero);
        assertEquals(allLanesMask(), mask);
        // equal everywhere -> no differing bits.
        assertEquals(0, Simd8.compareToBitmask(v, v));
    }

    @Test
    void lookup16SelectsByLowNibble() {
        // table[i] = i + 1, so low nibble n -> n+1.
        int[] table = new int[16];
        for (int i = 0; i < 16; i++) {
            table[i] = i + 1;
        }
        ByteVector vec = Simd8.lookupTable(table);
        assertEquals(5, lane(Simd8.lookup16(vec, Simd8.splat(0x04)), 0));
        assertEquals(16, lane(Simd8.lookup16(vec, Simd8.splat(0x0F)), 0));
        // High bits are masked off: 0x1F has low nibble 15 -> 16.
        assertEquals(16, lane(Simd8.lookup16(vec, Simd8.splat(0x1F)), 0));
    }

    @Test
    void lookup16RejectsBadTable() {
        assertThrows(IllegalArgumentException.class, () -> Simd8.lookupTable(new int[4]));
    }

    @Test
    void toBitmaskExtractsHighBitPerLane() {
        long allOnes = allLanesMask();
        // High bit set in every lane -> all mask bits set.
        assertEquals(allOnes, Simd8.toBitmask(Simd8.splat(0x80)));
        assertEquals(allOnes, Simd8.toBitmask(Simd8.splat(0xFF)));
        // High bit clear in every lane -> mask all zero.
        assertEquals(0, Simd8.toBitmask(Simd8.splat(0x01)));
        assertEquals(0, Simd8.toBitmask(Simd8.splat(0x7F)));
        // Mixed lanes: mask of bytes whose high bit is set.
        byte[] data = new byte[Simd8.SIZE];
        for (int i = 0; i < Simd8.SIZE; i++) {
            data[i] = (byte) ((i % 2 == 0) ? 0x80 : 0x01);
        }
        long expected = 0;
        for (int i = 0; i < Simd8.SIZE; i++) {
            if (i % 2 == 0) {
                expected |= (1L << i);
            }
        }
        assertEquals(expected, Simd8.toBitmask(Simd8.load(MemorySegment.ofArray(data), 0)));
    }

    @Test
    void getBitBitmaskMasksSingleBit() {
        long allOnes = allLanesMask();
        // Bit 7 = high bit of every lane.
        assertEquals(allOnes, Simd8.getBitBitmask(Simd8.splat(0x80), 7));
        assertEquals(0, Simd8.getBitBitmask(Simd8.splat(0x01), 7));
        // Bit 3 of 0x08 is set in every lane.
        assertEquals(allOnes, Simd8.getBitBitmask(Simd8.splat(0x08), 3));
    }

    @Test
    void maxMinAreUnsigned() {
        // 200 > 100 unsigned, even though as signed bytes 200 is -56.
        assertEquals(200, lane(Simd8.maxVal(Simd8.splat(200), Simd8.splat(100)), 0));
        assertEquals(100, lane(Simd8.minVal(Simd8.splat(200), Simd8.splat(100)), 0));
    }

    @Test
    void unsignedLteqGteq() {
        // 200 <= 100 is false; 200 >= 100 is true (unsigned).
        assertEquals(0x00, lane(Simd8.lteq(Simd8.splat(200), Simd8.splat(100)), 0));
        assertEquals(0xFF, lane(Simd8.gteq(Simd8.splat(200), Simd8.splat(100)), 0));
        // 100 <= 200 is true; 100 >= 200 is false.
        assertEquals(0xFF, lane(Simd8.lteq(Simd8.splat(100), Simd8.splat(200)), 0));
        assertEquals(0x00, lane(Simd8.gteq(Simd8.splat(100), Simd8.splat(200)), 0));
        // Equal values satisfy both.
        assertEquals(0xFF, lane(Simd8.lteq(Simd8.splat(100), Simd8.splat(100)), 0));
        assertEquals(0xFF, lane(Simd8.gteq(Simd8.splat(100), Simd8.splat(100)), 0));
    }
}