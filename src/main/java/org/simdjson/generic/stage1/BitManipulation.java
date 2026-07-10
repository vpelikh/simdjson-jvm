package org.simdjson.generic.stage1;

import java.lang.foreign.MemorySegment;

/**
 * Small bit-manipulation utilities used by the stage-1 scanners.
 *
 * <p>Ports of the C++ scalar helpers in
 * {@code include/simdjson/fallback/bitmanipulation.h} and the portable
 * {@code prefix_xor} routine from {@code arm64/bitmask.h}. These are backend-agnostic
 * 64-bit integer operations that both the vector and scalar paths rely on.
 */
public final class BitManipulation {

    private BitManipulation() {
        // no instantiation
    }

    /**
     * The number of set bits in {@code bits}. Port of {@code count_ones}.
     *
     * @param bits the 64-bit word to count
     * @return the popcount, in {@code 0..64}
     */
    public static int countOnes(long bits) {
        return Long.bitCount(bits);
    }

    /**
     * The number of trailing zero bits of {@code inputNum}. As in the C++ helper, the
     * result is undefined for {@code inputNum == 0} (Java returns {@code 64}).
     *
     * @param inputNum the word to inspect
     * @return the index of the lowest set bit
     */
    public static int trailingZeroes(long inputNum) {
        return Long.numberOfTrailingZeros(inputNum);
    }

    /**
     * The number of leading zero bits of {@code inputNum}. As in the C++ helper, the
     * result is undefined for {@code inputNum == 0} (Java returns {@code 64}).
     *
     * @param inputNum the word to inspect
     * @return the index of the highest set bit, counted from the MSB
     */
    public static int leadingZeroes(long inputNum) {
        return Long.numberOfLeadingZeros(inputNum);
    }

    /**
     * Clear the lowest set bit of {@code bits}. Port of {@code clear_lowest_bit}.
     *
     * @param bits the word whose lowest set bit is cleared
     * @return {@code bits & (bits - 1)}
     */
    public static long clearLowestBit(long bits) {
        return bits & (bits - 1);
    }

    /**
     * Reverse the bit order of a 64-bit word. Port of {@code reverse_bits}.
     *
     * @param bits the word to reverse
     * @return the bit-reversed word
     */
    public static long reverseBits(long bits) {
        return Long.reverse(bits);
    }

    /**
     * Clear the leading (most significant) set bit of {@code revBits}. Port of the C++
     * arm64 {@code zero_leading_bit}: it flips the bit at index {@code 63 - leadingZeroes}
     * (the MSB once {@code leadingZeroes} leading bits are skipped). The C++ doc notes the
     * result is unused when {@code leadingZeroes >= 63}.
     *
     * @param revBits       the (bit-reversed) word whose leading set bit is cleared
     * @param leadingZeroes how many leading zero bits there are, equalling the MSB position
     * @return {@code revBits ^ (0x8000000000000000L >>> leadingZeroes)}
     */
    public static long zeroLeadingBit(long revBits, int leadingZeroes) {
        return revBits ^ (0x8000000000000000L >>> leadingZeroes);
    }

    /**
     * Perform a "cumulative bitwise XOR," flipping bits each time a 1 is encountered.
     *
     * <p>For example, {@code prefix_xor(00100100) == 00011100}. This is the portable
     * (non-CLMUL, non-PMULL) formulation from the C++ ARM reference.
     *
     * @param bitmask the bitmask whose prefix is xored
     * @return the prefix-xored bitmask
     */
    public static long prefixXor(long bitmask) {
        long b = bitmask;
        b ^= b << 1;
        b ^= b << 2;
        b ^= b << 4;
        b ^= b << 8;
        b ^= b << 16;
        b ^= b << 32;
        return b;
    }

    /**
     * Skip the last character if it is partial UTF-8. Port of {@code trim_partial_utf8}.
     *
     * <p>Given the final up-to-three bytes, if the buffer ends in the middle of a
     * multi-byte sequence, shorten {@code len} to drop just enough trailing bytes so
     * that it ends on a character boundary. A leading byte {@code >= 0xc0} with fewer
     * continuation bytes than its width at the end is assumed "partial".
     *
     * @param buf the input buffer (readable for {@code len} bytes)
     * @param len the current length (length of meaningful data in {@code buf})
     * @return the trimmed length
     */
    public static long trimPartialUtf8(MemorySegment buf, long len) {
        if (len < 3) {
            switch ((int) len) {
                case 2:
                    if (ubyte(buf, len - 1) >= 0xc0) { return len - 1; } // 2-, 3- and 4-byte chars w/ 1 byte left
                    if (ubyte(buf, len - 2) >= 0xe0) { return len - 2; } // 3- and 4-byte chars w/ 2 bytes left
                    return len;
                case 1:
                    if (ubyte(buf, len - 1) >= 0xc0) { return len - 1; } // 2-, 3- and 4-byte chars w/ 1 byte left
                    return len;
                case 0:
                default:
                    return len;
            }
        }
        if (ubyte(buf, len - 1) >= 0xc0) { return len - 1; } // 2-, 3- and 4-byte chars w/ 1 byte left
        if (ubyte(buf, len - 2) >= 0xe0) { return len - 2; } // 3- and 4-byte chars w/ 2 bytes left
        if (ubyte(buf, len - 3) >= 0xf0) { return len - 3; } // 4-byte chars w/ 3 bytes left
        return len;
    }

    /** Read the unsigned byte at {@code offset} from {@code segment}. */
    private static int ubyte(MemorySegment segment, long offset) {
        return segment.get(java.lang.foreign.ValueLayout.JAVA_BYTE, offset) & 0xff;
    }
}