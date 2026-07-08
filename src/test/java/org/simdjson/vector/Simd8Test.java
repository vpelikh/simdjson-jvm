package org.simdjson.vector;

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the {@link Simd8} byte wrapper over the Vector API: the ops used by the
 * future stage-1 kernels (splat/load, bitwise, equality, unsigned comparisons, shifts,
 * saturating add/sub, bitmasks, and {@code lookup16}).
 *
 * <p>These tests assert per-lane semantics against unsigned byte values and the
 * 0xFF/0x00 mask conventions, matching the C++ {@code simd8<uint8_t>} contract. Lanes are
 * read back by {@link Simd8#store(byte[], int)}.
 */
class Simd8Test {

    private static int lane(Simd8 v, int i) {
        MemorySegment out = MemorySegment.ofArray(new byte[Simd8.SIZE]);
        v.store(out, 0);
        return out.get(ValueLayout.JAVA_BYTE, i) & 0xFF;
    }

    @Test
    void splatAndZero() {
        Simd8 ones = Simd8.splat(0xFF);
        assertTrue(ones.allBitsSet());
        Simd8 zero = Simd8.zero();
        assertTrue(zero.bitsNotSetAnywhere());
        assertEquals(Simd8.SIZE, ones.size());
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
        Simd8 v = Simd8.load(seg, 0);
        for (int i = 0; i < Simd8.SIZE; i++) {
            assertEquals(data[i] & 0xFF, lane(v, i));
        }
    }

    @Test
    void bitwiseAndOrXorAndNot() {
        Simd8 a = Simd8.splat(0b1100);
        Simd8 b = Simd8.splat(0b1010);
        assertEquals(0b1110, lane(a.or(b), 0));
        assertEquals(0b0110, lane(a.xor(b), 0));
        assertEquals(0b0100, lane(a.andNot(b), 0));
        // a & b = 0b1000.
        Simd8 c = Simd8.splat(0b1100).and(Simd8.splat(0b1010));
        assertEquals(0b1000, lane(c, 0));
    }

    @Test
    void equalityMaskUsesFfLanes() {
        Simd8 v = Simd8.splat(42);
        assertEquals(0xFF, lane(v.eq(Simd8.splat(42)), 0));
        assertEquals(0x00, lane(v.eq(Simd8.splat(43)), 0));
    }

    @Test
    void unsignedSaturatingAddSub() {
        // 200 + 100 saturates to 255 (unsigned).
        assertEquals(0xFF, lane(Simd8.splat(200).saturatingAdd(Simd8.splat(100)), 0));
        // 100 - 200 saturates to 0 (unsigned).
        assertEquals(0x00, lane(Simd8.splat(100).saturatingSub(Simd8.splat(200)), 0));
        // 200 - 100 = 100.
        assertEquals(100, lane(Simd8.splat(200).saturatingSub(Simd8.splat(100)), 0));
    }

    @Test
    void unsignedGtBits() {
        // gt_bits(a,b) = saturated(a-b): nonzero iff a > b.
        assertTrue(lane(Simd8.splat(200).gtBits(Simd8.splat(100)), 0) != 0);
        assertEquals(0x00, lane(Simd8.splat(100).gtBits(Simd8.splat(200)), 0));
        assertEquals(0x00, lane(Simd8.splat(100).gtBits(Simd8.splat(100)), 0));
    }

    @Test
    void shifts() {
        assertEquals(0x80, lane(Simd8.splat(1).shl(7), 0));
        assertEquals(0x00, lane(Simd8.splat(0x80).shl(1), 0)); // overflow masked
        assertEquals(0x0F, lane(Simd8.splat(0xFF).shr(4), 0));
    }

    @Test
    void bitmaskOps() {
        Simd8 v = Simd8.splat(0x80);
        assertTrue(v.anyBitSet());
        assertEquals(0xFF, lane(v.anyBitSetResult(), 0));
        // compareToBitmask: differs from zero everywhere (bit mask all ones).
        Simd8 zero = Simd8.zero();
        long mask = v.compareToBitmask(zero);
        assertEquals((1L << Simd8.SIZE) - 1, mask);
        // equal everywhere -> no differing bits.
        assertEquals(0, v.compareToBitmask(v));
    }

    @Test
    void lookup16SelectsByLowNibble() {
        // table[i] = i + 1, so low nibble n -> n+1.
        int[] table = new int[16];
        for (int i = 0; i < 16; i++) {
            table[i] = i + 1;
        }
        jdk.incubator.vector.ByteVector vec = Simd8.lookupTable(table);
        assertEquals(5, lane(Simd8.splat(0x04).lookup16(vec), 0));
        assertEquals(16, lane(Simd8.splat(0x0F).lookup16(vec), 0));
        // High bits are masked off: 0x1F has low nibble 15 -> 16.
        assertEquals(16, lane(Simd8.splat(0x1F).lookup16(vec), 0));
    }

    @Test
    void lookup16RejectsBadTable() {
        assertThrows(IllegalArgumentException.class, () -> Simd8.lookupTable(new int[4]));
    }

    @Test
    void toBitmaskExtractsHighBitPerLane() {
        int allOnes = (1 << Simd8.SIZE) - 1;
        // High bit set in every lane -> all mask bits set.
        assertEquals(allOnes, Simd8.splat(0x80).toBitmask());
        assertEquals(allOnes, Simd8.splat(0xFF).toBitmask());
        // High bit clear in every lane -> mask all zero.
        assertEquals(0, Simd8.splat(0x01).toBitmask());
        assertEquals(0, Simd8.splat(0x7F).toBitmask());
        // Mixed lanes: mask of bytes whose high bit is set.
        byte[] data = new byte[Simd8.SIZE];
        for (int i = 0; i < Simd8.SIZE; i++) {
            data[i] = (byte) ((i % 2 == 0) ? 0x80 : 0x01);
        }
        int expected = 0;
        for (int i = 0; i < Simd8.SIZE; i++) {
            if (i % 2 == 0) {
                expected |= (1 << i);
            }
        }
        assertEquals(expected, Simd8.load(MemorySegment.ofArray(data), 0).toBitmask());
    }

    @Test
    void getBitBitmaskMasksSingleBit() {
        int allOnes = (1 << Simd8.SIZE) - 1;
        // Bit 7 = high bit of every lane.
        assertEquals(allOnes, Simd8.splat(0x80).getBitBitmask(7));
        assertEquals(0, Simd8.splat(0x01).getBitBitmask(7));
        // Bit 3 of 0x08 is set -> all lanes; bit 3 of 0x02 is unset -> zero.
        assertEquals(allOnes, Simd8.splat(0x08).getBitBitmask(3));
        assertEquals(0, Simd8.splat(0x02).getBitBitmask(3));
        // Bit 0 of 0x01 is set.
        assertEquals(allOnes, Simd8.splat(0x01).getBitBitmask(0));
        // Out-of-range bit index rejected.
        assertThrows(IllegalArgumentException.class, () -> Simd8.splat(1).getBitBitmask(8));
    }

    @Test
    void unsignedMaxValMinVal() {
        // 200 is 0xC8 = -56 signed; unsigned max/min must treat it as 200 (> 100).
        assertEquals(200, lane(Simd8.splat(100).maxVal(Simd8.splat(200)), 0));
        assertEquals(200, lane(Simd8.splat(200).maxVal(Simd8.splat(100)), 0));
        assertEquals(100, lane(Simd8.splat(100).minVal(Simd8.splat(200)), 0));
        assertEquals(100, lane(Simd8.splat(200).minVal(Simd8.splat(100)), 0));
    }

    @Test
    void unsignedLteqGteq() {
        // 200 <= 100 is false; 200 >= 100 is true (unsigned).
        assertEquals(0x00, lane(Simd8.splat(200).lteq(Simd8.splat(100)), 0));
        assertEquals(0xFF, lane(Simd8.splat(200).gteq(Simd8.splat(100)), 0));
        // 100 <= 200 is true; 100 >= 200 is false.
        assertEquals(0xFF, lane(Simd8.splat(100).lteq(Simd8.splat(200)), 0));
        assertEquals(0x00, lane(Simd8.splat(100).gteq(Simd8.splat(200)), 0));
        // Equal values satisfy both.
        assertEquals(0xFF, lane(Simd8.splat(100).lteq(Simd8.splat(100)), 0));
        assertEquals(0xFF, lane(Simd8.splat(100).gteq(Simd8.splat(100)), 0));
    }
}