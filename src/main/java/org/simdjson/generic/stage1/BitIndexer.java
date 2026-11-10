package org.simdjson.generic.stage1;

import org.simdjson.internal.SimdArchitecture;
import org.simdjson.vector.Simd8;

import jdk.incubator.vector.ByteVector;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Writes structural indexes from a 64-bit bitmask into the structural_indexes buffer.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::bit_indexer}
 * ({@code src/generic/stage1/json_structural_indexer.h}). It dispatches on the target
 * architecture, mirroring the C++ {@code SIMDJSON_PREFER_REVERSE_BITS} {@code #if}: on arm64
 * it bit-reverses the word once and writes via leading-zero counts; on x64 it writes via
 * trailing-zero / clear-lowest. Both produce identical indexes ({@code idx + bitpos}).
 */
public final class BitIndexer {

    /** The structural indexes buffer being filled. */
    private final MemorySegment segment;

    /** The next slot to write (mirrors the C++ {@code tail} pointer). */
    private int tail;

    /** Whether to use the arm64 reverse-bits write path ({@code SIMDJSON_PREFER_REVERSE_BITS}). */
    private final boolean arm64;

    /**
     * Byte-positions {@code 0..63} used by the compress-based fast path (mirrors the C++
     * icelake constant {@code _mm512_set_epi32(0x3f3e...00)}). Non-null only when the host's
     * preferred species has 64 lanes, where {@link ByteVector#compress} maps to a hardware
     * {@code vpcompressb}.
     */
    private final ByteVector positions;

    /** One compress-path store is 16 ints = 64 bytes; up to four (64 positions) are issued. */
    private static final int COMPRESS_STORE_BYTES = 64;

    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;

    /**
     * @param segment the structural indexes buffer (must be large enough to hold all indexes,
     *        plus the padding sentinels)
     */
    public BitIndexer(MemorySegment segment) {
        this(segment, SimdArchitecture.isArm64());
    }

    /** Create a bit indexer forcing the arm64 or x64 write path (mainly for tests). */
    BitIndexer(MemorySegment segment, boolean arm64) {
        this.segment = segment;
        this.tail = 0;
        this.arm64 = arm64;
        if (Simd8.SIZE == 64) {
            byte[] pos = new byte[64];
            for (int i = 0; i < 64; i++) {
                pos[i] = (byte) i;
            }
            this.positions = ByteVector.fromArray(Simd8.species(), pos, 0);
        } else {
            this.positions = null;
        }
    }

    /** The number of structural indexes written so far. */
    public int count() {
        return tail;
    }

    /** The structural-indexes segment being filled. */
    public MemorySegment segment() {
        return segment;
    }

    /**
     * Read the {@code uint32_t} structural index at slot {@code i} directly (bypassing the
     * write cursor). Mirrors accessing {@code parser.structural_indexes[i]}.
     */
    public int readAt(int i) {
        return segment.get(INT, (long) i * 4);
    }

    /**
     * Write a raw {@code uint32_t} at slot {@code i} directly (bypassing the write cursor).
     * Mirrors assigning {@code parser.structural_indexes[i] = value}.
     */
    public void writeAt(int i, long value) {
        segment.set(INT, (long) i * 4, (int) value);
    }

    /**
     * Write one index at {@code tail + slot} and return the updated live bit word. The word is
     * threaded as a local, not read back from {@link #worker}, so the write path keeps it in a
     * register instead of touching the field once per written index.
     *
     * <p>Faithful to the C++ {@code bit_indexer::write_index}: on arm64
     * ({@code SIMDJSON_PREFER_REVERSE_BITS}) the word is already bit-reversed and we use
     * {@code leading_zeroes} + {@code zero_leading_bit}; on x64 we use
     * {@code trailing_zeroes} + {@code clear_lowest_bit}. Both yield {@code idx + bitpos}.
     */
    private long writeIndex(int slot, long idx, long w) {
        if (arm64) {
            int lz = BitManipulation.leadingZeroes(w);
            segment.set(INT, (long) (tail + slot) * 4, (int) (idx + lz));
            return BitManipulation.zeroLeadingBit(w, lz);
        } else {
            segment.set(INT, (long) (tail + slot) * 4, (int) (idx + BitManipulation.trailingZeroes(w)));
            return BitManipulation.clearLowestBit(w);
        }
    }

    /**
     * Literal port of the C++ {@code write_indexes<START, N>} + {@code write_indexes_stepped<START, END, STEP>}
     * chain ({@code STEP = 4}, {@code STEP_UNTIL = 24}, the defaults when
     * {@code SIMDJSON_STRUCTURAL_INDEXER_STEP} is unset).
     *
     * <p>Faithful to C++: each unrolled step writes a full group of {@code STEP} indexes
     * <em>unconditionally</em> (even past the valid {@code n} set bits), recursing only while
     * {@code (start + STEP) < cnt}. This deliberately writes more indexes than there are set bits
     * when {@code cnt % STEP != 0}, exactly as documented in the C++ comment ("will potentially
     * store extra values beyond end of valid bits"); those slots are immediately overwritten by
     * the next {@link #write} or by the {@code [n] = len} padding sentinels.
     */
    private long writeIndexesStepped(long idx, int n, long w) {
        final int STEP = 4;
        final int STEP_UNTIL = 24;
        int start = 0;
        // write_indexes_stepped<0, STEP_UNTIL, STEP>: at each level write STEP indexes
        // unconditionally, then recurse while (start+STEP) < END && (start+STEP) < cnt.
        while (true) {
            for (int s = 0; s < STEP; s++) {
                w = writeIndex(start + s, idx, w);
            }
            if ((start + STEP) < STEP_UNTIL && (start + STEP) < n) {
                start += STEP;
            } else {
                break;
            }
        }
        // write_indexes_stepped returns; the C++ write() then loops i in [STEP_UNTIL, cnt).
        int i = start + STEP;
        while (i < n) {
            w = writeIndex(i, idx, w);
            i++;
        }
        return w;
    }

    /**
     * Flatten the values in {@code bits}: they are to have the value {@code idx} plus their
     * position in the bitvector, stored at {@code segment[tail]}, incrementing {@code tail}.
     *
     * <p>As in C++, through {@link #writeIndexesStepped} this may write extra values beyond
     * the end of the valid bits (one padded group of four), so {@code segment} must be large
     * enough to hold them; {@code tail} advances only by the valid count {@code cnt}.
     *
     * <p>Mirrors the C++ {@code #if SIMDJSON_PREFER_REVERSE_BITS} in {@code write()}: the
     * bit word is bit-reversed once up front on arm64 (the JIT compiles {@code Long.reverse} to
     * the ARM {@code rbit} instruction), then the per-bit path uses leading-zero counts.
     *
     * @param idx  the base byte offset of the block these bits describe
     * @param bits the bitmask of structural positions within the block
     */
    public void write(long idx, long bits) {
        if (bits == 0) {
            return;
        }
        int cnt = Long.bitCount(bits);
        // Compress-based path (the C++ icelake bit_indexer::write). It issues whole 16-int stores,
        // so it needs up to 64 spare slots; only take it when the remaining buffer covers the
        // widest store (the tail of a document falls back to the scalar path below).
        if (positions != null
                && (long) tail * 4 + 4L * COMPRESS_STORE_BYTES <= segment.byteSize()) {
            tail += Simd8.writeCompressedIndexes(positions, bits, idx, segment, (long) tail * 4);
            return;
        }
        // Mirrors the C++ write(): reverse once up front on arm64 (SIMDJSON_PREFER_REVERSE_BITS),
        // then the stepped chain flattens the word. The word is threaded as a local (see
        // writeIndex) rather than stored back to `worker` after every bit.
        long w = arm64 ? BitManipulation.reverseBits(bits) : bits;
        if (arm64) {
            // On the arm64 path, write the first four indexes unconditionally and
            // then continue by groups of two, which wastes less work for the typical block (four to
            // eight structural characters) than the generic groups-of-four chain.
            writeIndexesSteppedArm64(idx, cnt, w);
        } else {
            writeIndexesStepped(idx, cnt, w);
        }
        tail += cnt;
    }

    /**
     * The arm64-specific {@code bit_indexer::write} body: {@code
     * write_indexes<0, 4>} (four indexes), then {@code write_indexes_stepped<4, 24, 2>} (groups of
     * two while fewer than 24 set bits), then the scalar loop from 24. Returns the live word.
     */
    private long writeIndexesSteppedArm64(long idx, int cnt, long w) {
        final int STEP_UNTIL = 24;
        final int STEP = 2;
        // write_indexes<0, 4>: four indexes unconditionally.
        for (int s = 0; s < 4; s++) {
            w = writeIndex(s, idx, w);
        }
        if (4 < cnt) {
            // write_indexes_stepped<4, 24, 2>.
            w = writeIndexesSteppedRange(idx, 4, STEP_UNTIL, STEP, cnt, w);
        }
        // Past 24: same scalar loop as the generic path.
        for (int i = STEP_UNTIL; i < cnt; i++) {
            w = writeIndex(i, idx, w);
        }
        return w;
    }

    /**
     * Literal port of {@code write_indexes_stepped<START, END, STEP>}: write {@code STEP} indexes
     * at {@code START} unconditionally, then recurse at {@code START + STEP} while
     * {@code START + STEP < END} and {@code START + STEP < cnt}. Returns the live word.
     */
    private long writeIndexesSteppedRange(long idx, int start, int end, int step, int cnt, long w) {
        int s = start;
        while (true) {
            for (int k = 0; k < step; k++) {
                w = writeIndex(s + k, idx, w);
            }
            if (s + step < end && s + step < cnt) {
                s += step;
            } else {
                return w;
            }
        }
    }
}