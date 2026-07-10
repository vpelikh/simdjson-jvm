package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Exercises the portable bit-manipulation helpers ported from the C++ fallback and ARM
 * heads ({@code include/simdjson/fallback/bitmanipulation.h}, {@code arm64/bitmask.h}).
 */
class BitManipulationTest {

    @Test
    void countOnesMatchesPopcount() {
        assertEquals(0, BitManipulation.countOnes(0));
        assertEquals(1, BitManipulation.countOnes(0x8000_0000_0000_0000L));
        assertEquals(3, BitManipulation.countOnes(0b101001));
        assertEquals(64, BitManipulation.countOnes(-1L));
    }

    @Test
    void trailingZeroesOfKnownValues() {
        assertEquals(0, BitManipulation.trailingZeroes(1));
        assertEquals(3, BitManipulation.trailingZeroes(0b01000));
        assertEquals(0, BitManipulation.trailingZeroes(-1L));
        assertEquals(63, BitManipulation.trailingZeroes(Long.MIN_VALUE));
    }

    @Test
    void leadingZeroesOfKnownValues() {
        assertEquals(0, BitManipulation.leadingZeroes(-1L));
        assertEquals(63, BitManipulation.leadingZeroes(1));
        assertEquals(0, BitManipulation.leadingZeroes(Long.MIN_VALUE));
        assertEquals(1, BitManipulation.leadingZeroes(0x4000_0000_0000_0000L));
    }

    @Test
    void clearLowestBitClearsOnlyTheLowest() {
        assertEquals(0b0100, BitManipulation.clearLowestBit(0b0110));
        assertEquals(0, BitManipulation.clearLowestBit(1));
        assertEquals(0b1000, BitManipulation.clearLowestBit(0b1100));
    }

    @Test
    void reverseBitsReversesEveryBit() {
        assertEquals(0L, BitManipulation.reverseBits(0));
        assertEquals(Long.MIN_VALUE, BitManipulation.reverseBits(1));
        assertEquals(1L, BitManipulation.reverseBits(Long.MIN_VALUE));
        assertEquals(0x0101_0101_0101_0101L, BitManipulation.reverseBits(0x8080_8080_8080_8080L));
    }

    @Test
    void prefixXorCascadesThroughSetBits() {
        // The ARM reference example, restricted to the low byte: prefix_xor(00100100) == 00011100.
        assertEquals(0b00011100, BitManipulation.prefixXor(0b00100100) & 0xFF);
        assertEquals(0, BitManipulation.prefixXor(0));
        // Full cascade over every bit produces the 0101... pattern.
        assertEquals(0x5555_5555_5555_5555L, BitManipulation.prefixXor(-1L));
    }
}