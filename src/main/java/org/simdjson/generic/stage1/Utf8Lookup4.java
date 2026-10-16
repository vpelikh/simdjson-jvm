package org.simdjson.generic.stage1;


import org.simdjson.vector.Simd8;
import org.simdjson.vector.Simd8x64;

import jdk.incubator.vector.ByteVector;

import java.lang.foreign.MemorySegment;

/**
 * The "lookup4" UTF-8 validation algorithm, operating on SIMD blocks.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::utf8_validation::utf8_checker}
 * and its helpers ({@code src/generic/stage1/utf8_lookup4_algorithm.h}).
 *
 * <p>It runs in stage 1: each 64-byte block is fed through {@link #checkNextInput(Simd8x64)},
 * and at the end {@link #checkEof()} / {@link #hasErrors()} decide correctness.
 */
public final class Utf8Lookup4 {

    // Bit flags (matching the C++ constants).
    private static final int TOO_SHORT = 1 << 0;
    private static final int TOO_LONG = 1 << 1;
    private static final int OVERLONG_3 = 1 << 2;
    private static final int TOO_LARGE = 1 << 3;
    private static final int SURROGATE = 1 << 4;
    private static final int OVERLONG_2 = 1 << 5;
    private static final int TOO_LARGE_1000 = 1 << 6;
    private static final int OVERLONG_4 = 1 << 6; // same bit as TOO_LARGE_1000
    private static final int TWO_CONTS = 1 << 7;

    // Lookup-16 tables for check_special_cases, from the C++ utf8_lookup4_algorithm.h.
    private static final int[] BYTE_1_HIGH_TABLE = new int[]{
        TOO_LONG, TOO_LONG, TOO_LONG, TOO_LONG,
        TOO_LONG, TOO_LONG, TOO_LONG, TOO_LONG,
        TWO_CONTS, TWO_CONTS, TWO_CONTS, TWO_CONTS,
        TOO_SHORT | OVERLONG_2,
        TOO_SHORT,
        TOO_SHORT | OVERLONG_3 | SURROGATE,
        TOO_SHORT | TOO_LARGE | TOO_LARGE_1000 | OVERLONG_4
    };

    private static final int[] BYTE_1_LOW_TABLE = new int[]{
        TOO_SHORT | TOO_LONG | TWO_CONTS | OVERLONG_3 | OVERLONG_2 | OVERLONG_4,
        TOO_SHORT | TOO_LONG | TWO_CONTS | OVERLONG_2,
        TOO_SHORT | TOO_LONG | TWO_CONTS, TOO_SHORT | TOO_LONG | TWO_CONTS,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000 | SURROGATE,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000,
        TOO_SHORT | TOO_LONG | TWO_CONTS | TOO_LARGE | TOO_LARGE_1000
    };

    private static final int[] BYTE_2_HIGH_TABLE = new int[]{
        TOO_SHORT, TOO_SHORT, TOO_SHORT, TOO_SHORT,
        TOO_SHORT, TOO_SHORT, TOO_SHORT, TOO_SHORT,
        TOO_LONG | OVERLONG_2 | TWO_CONTS | OVERLONG_3 | TOO_LARGE_1000 | OVERLONG_4,
        TOO_LONG | OVERLONG_2 | TWO_CONTS | OVERLONG_3 | TOO_LARGE,
        TOO_LONG | OVERLONG_2 | TWO_CONTS | SURROGATE | TOO_LARGE,
        TOO_LONG | OVERLONG_2 | TWO_CONTS | SURROGATE | TOO_LARGE,
        TOO_SHORT, TOO_SHORT, TOO_SHORT, TOO_SHORT
    };

    // Vectorized duplicates of the lookup tables above, built once (not per checkSpecialCases call).
    private static final ByteVector BYTE_1_HIGH_TABLE_VEC = Simd8.lookupTable(BYTE_1_HIGH_TABLE);
    private static final ByteVector BYTE_1_LOW_TABLE_VEC = Simd8.lookupTable(BYTE_1_LOW_TABLE);
    private static final ByteVector BYTE_2_HIGH_TABLE_VEC = Simd8.lookupTable(BYTE_2_HIGH_TABLE);

    /**
     * Tail sentinel used by {@code is_incomplete} (port of the C++ {@code max_array}), sized to
     * the current SIMD lane count and rendered as a {@link ByteVector}, built once.
     */
    private static final ByteVector MAX_VALUE;

    static {
        // max_array: all 0xff except the final three tail bytes (the lead-byte upper bounds
        // 0xf0-1, 0xe0-1, 0xc0-1 = 0xef, 0xdf, 0xbf), matching the C++ is_incomplete constant
        // table (which loads the last simd8-lane bytes). Filled and copied into a byte
        // MemorySegment, then loaded directly into a ByteVector.
        MemorySegment max = MemorySegment.ofArray(new byte[Simd8.SIZE]);
        max.fill((byte) 0xff);
        // Tail sentinels 0xf0-1, 0xe0-1, 0xc0-1 = 0xef, 0xdf, 0xbf, bulk-copied into the last bytes.
        MemorySegment tail = MemorySegment.ofArray(new byte[]{(byte) 0xef, (byte) 0xdf, (byte) 0xbf});
        MemorySegment.copy(tail, 0, max, max.byteSize() - tail.byteSize(), tail.byteSize());
        MAX_VALUE = Simd8.load(max, 0);
    }

    // If this is nonzero, there has been a UTF-8 error.
    private ByteVector error;

    // The last input we received.
    private ByteVector prevInputBlock;

    // Whether the last input we received was incomplete (used for ASCII fast path).
    private ByteVector prevIncomplete;

    /**
     * {@code true} when {@link #prevIncomplete} may be nonzero. C++ folds {@code prev_incomplete}
     * into {@code error} on every ASCII block with a single register {@code or} (free); in Java the
     * equivalent {@code Simd8.or} is a non-intrinsic vector op (the fields prevent the intrinsic
     * from binding), so skipping it when there is nothing to fold removes that cost on all-ASCII
     * input without changing behavior.
     */
    private boolean prevIncompleteSet;

    /**
     * Create an empty UTF-8 checker.
     */
    public Utf8Lookup4() {
        this.error = Simd8.zero();
        this.prevInputBlock = Simd8.zero();
        this.prevIncomplete = Simd8.zero();
        this.prevIncompleteSet = false;
    }

    /**
     * Check whether the current bytes are valid UTF-8, given the previous chunk.
     */
    private void checkUtf8Bytes(ByteVector input, ByteVector prevInput) {
        // Inlined: prev1/prev2/prev3, checkSpecialCases and checkMultibyteLengths, so no vector
        // value crosses a method boundary (candidates for the JIT to keep in registers).
        ByteVector prev1 = Simd8.prev(input, 1, prevInput);
        ByteVector prev2 = Simd8.prev(input, 2, prevInput);
        ByteVector prev3 = Simd8.prev(input, 3, prevInput);

        ByteVector byte1High = Simd8.lookup16(BYTE_1_HIGH_TABLE_VEC, Simd8.shr(prev1, 4));
        ByteVector byte1Low = Simd8.lookup16(BYTE_1_LOW_TABLE_VEC, Simd8.and(prev1, Simd8.SPLAT_0x0F));
        ByteVector byte2High = Simd8.lookup16(BYTE_2_HIGH_TABLE_VEC, Simd8.shr(input, 4));
        ByteVector sc = Simd8.and(Simd8.and(byte1High, byte1Low), byte2High);

        ByteVector isThirdByte = Simd8.saturatingSub(prev2, Simd8.SPLAT_0x60);
        ByteVector isFourthByte = Simd8.saturatingSub(prev3, Simd8.SPLAT_0x70);
        ByteVector must23 = Simd8.or(isThirdByte, isFourthByte);
        ByteVector must23_80 = Simd8.and(must23, Simd8.SPLAT_0x80);
        ByteVector mc = Simd8.xor(must23_80, sc);

        this.error = Simd8.or(this.error, mc);
    }

    /**
     * The only problem that can happen at EOF is that a multibyte character is too short,
     * or a byte value too large in the last bytes. Call after all input has been scanned.
     */
    public void checkEof() {
        // If the previous block had incomplete UTF-8 characters at the end, an ASCII block can't
        // possibly finish them.
        this.error = Simd8.or(this.error, prevIncomplete);
    }

    /**
     * Check the next 64-byte block.
     *
     * @param input the block
     */
    public void checkNextInput(Simd8x64 input) {
        if (input.isAscii()) {
            if (prevIncompleteSet) {
                this.error = Simd8.or(this.error, prevIncomplete);
            }
        } else {
            int n = Simd8x64.NUM_CHUNKS;
            for (int i = 0; i < n; i++) {
                ByteVector prev = (i == 0) ? prevInputBlock : input.chunk(i - 1);
                checkUtf8Bytes(input.chunk(i), prev);
            }
            this.prevIncomplete = isIncomplete(input.chunk(n - 1));
            this.prevIncompleteSet = Simd8.anyBitSet(this.prevIncomplete);
            this.prevInputBlock = input.chunk(n - 1);
        }
    }

    /**
     * Check the next block given a precomputed "any high bit set" mask. When the mask is zero
     * (pure ASCII, the overwhelmingly common case in JSON) this is a single scalar check and no
     * vector value crosses a call boundary. Otherwise the chunks are loaded and the full
     * per-chunk validation is run.
     *
     * @param anyHigh mask with one bit per block byte, set where the byte has its high bit set
     */
    public void checkNextAscii(boolean ascii, MemorySegment block, long offset) {
        if (ascii) {
            if (prevIncompleteSet) {
                this.error = Simd8.or(this.error, prevIncomplete);
            }
        } else {
            ByteVector prev = prevInputBlock;
            ByteVector last = prev;
            for (int i = 0; i < Simd8x64.NUM_CHUNKS; i++) {
                ByteVector c = Simd8.load(block, offset + (long) i * Simd8.SIZE);
                checkUtf8Bytes(c, prev);
                prev = c;
                last = c;
            }
            this.prevIncomplete = isIncomplete(last);
            this.prevIncompleteSet = Simd8.anyBitSet(this.prevIncomplete);
            this.prevInputBlock = last;
        }
    }

    /**
     * The accumulated error code.
     *
     * @return {@code true} if there is a UTF-8 error
     */
    public boolean hasErrors() {
        return Simd8.anyBitSet(error);
    }

    private static ByteVector checkSpecialCases(ByteVector input, ByteVector prev1) {
        ByteVector byte1High = Simd8.lookup16(BYTE_1_HIGH_TABLE_VEC, Simd8.shr(prev1, 4));
        ByteVector byte1Low = Simd8.lookup16(BYTE_1_LOW_TABLE_VEC, Simd8.and(prev1, Simd8.SPLAT_0x0F));
        ByteVector byte2High = Simd8.lookup16(BYTE_2_HIGH_TABLE_VEC, Simd8.shr(input, 4));
        return Simd8.and(Simd8.and(byte1High, byte1Low), byte2High);
    }

    private static ByteVector checkMultibyteLengths(ByteVector input, ByteVector prevInput, ByteVector sc) {
        ByteVector prev2 = Simd8.prev(input, 2, prevInput);
        ByteVector prev3 = Simd8.prev(input, 3, prevInput);
        ByteVector must23 = mustBe23Continuation(prev2, prev3);
        ByteVector must23_80 = Simd8.and(must23, Simd8.SPLAT_0x80);
        return Simd8.xor(must23_80, sc);
    }

    /**
     * Port of the per-kernel {@code must_be_2_3_continuation} (e.g. westmere):
     * is_third_byte = prev2.saturating_sub(0xe0 - 0x80); is_fourth_byte = prev3.saturating_sub(0xf0 - 0x80).
     */
    private static ByteVector mustBe23Continuation(ByteVector prev2, ByteVector prev3) {
        ByteVector isThirdByte = Simd8.saturatingSub(prev2, Simd8.SPLAT_0x60); // Only 111_____ will be >= 0x80
        ByteVector isFourthByte = Simd8.saturatingSub(prev3, Simd8.SPLAT_0x70); // Only 1111____ will be >= 0x80
        return Simd8.or(isThirdByte, isFourthByte);
    }

    private static ByteVector isIncomplete(ByteVector input) {
        // Port of the westmere/16-byte is_incomplete using the max_array tail.
        // If the previous input's last bytes look like the start of a multi-byte char that
        // ended at EOF, they were too short. max_array[-3..-1] = {0xef, 0xdf, 0xbf} (i.e.
        // 0xf0-1, 0xe0-1, 0xc0-1) for the top three bytes; the rest are 0xff.
        return Simd8.gtBits(input, MAX_VALUE);
    }
}