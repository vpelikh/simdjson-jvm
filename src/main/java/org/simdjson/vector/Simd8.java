package org.simdjson.vector;



import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorShuffle;
import jdk.incubator.vector.VectorSpecies;

import java.lang.foreign.MemorySegment;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * A byte-level SIMD helper surface around {@link ByteVector}, the Vector API analog of the
 * C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::simd8<uint8_t>} type
 * ({@code simd.h}).
 *
 * <p>This is the "shim layer" that isolates the SIMD kernel: the stage-1/stage-2 code
 * operates on raw {@link ByteVector} registers built over the input bytes.
 *
 * <p><strong>Why static, not an instance wrapper?</strong> The previous revision of this class
 * was an immutable instance wrapper around a single {@link ByteVector} field, and every
 * operation returned {@code new Simd8(...)}. Profiling (async-profiler + JFR) showed the JIT's
 * escape analysis did <em>not</em> scalarize that wrapper, so the stage-1 hot path allocated one
 * object per SIMD operation, dominating the per-parse allocation (20-28x the input size). The
 * equivalent raw {@code ByteVector} chains allocate nothing, because {@link ByteVector} values are
 * pure local registers that the JIT keeps in registers. This class therefore exposes the same
 * operations as <em>static</em> helpers that take and return {@link ByteVector} directly, so the
 * whole stage-1 kernel stays in locals/registers with zero per-operation allocation.
 *
 * <p>It deliberately exposes a small, intentionally named set of byte-level operations
 * mirroring the C++ {@code simd8<uint8_t>} surface used by the stage-1 kernels:
 * splat/zero/broadcast, load/store from a {@link MemorySegment}, bitwise and/or/xor,
 * equality comparisons to a mask, bit-shifts, saturating add/sub, min/max, and
 * {@code lookup_16} (pgather-style table lookup via {@code VectorShuffle}).
 *
 * <p>The natural lane count is the JVM's preferred SIMD width at runtime
 * ({@link ByteVector#SPECIES_PREFERRED}), so this single code path adapts to any host
 * (AVX-512, AVX2, NEON). All values are unsigned bytes ({@code 0..255}).
 */
public final class Simd8 {

    /** The number of bytes in a {@code Simd8} (the preferred species lane count). */
    public static final int SIZE = ByteVector.SPECIES_PREFERRED.length();

    private static final VectorSpecies<Byte> SP = ByteVector.SPECIES_PREFERRED;

    private static final ByteVector ZERO = ByteVector.broadcast(SP, (byte) 0);

    /** Splat {@code 0x0F} (low-nibble mask, UTF-8 check). */
    public static final ByteVector SPLAT_0x0F = splat(0x0F);
    /** Splat {@code '"'} ({@code 0x22}, string quote scan). */
    public static final ByteVector SPLAT_QUOTE = splat('"');
    /** Splat {@code '\\'} ({@code 0x5C}, escape scan). */
    public static final ByteVector SPLAT_BACKSLASH = splat('\\');
    /** Splat {@code 3} (the arm64 classify {@code (byte+3)} offset). */
    public static final ByteVector SPLAT_3 = splat(3);
    /** Splat {@code 0x20} (space, haswell classify curlify). */
    public static final ByteVector SPLAT_0x20 = splat(0x20);
    /** Splat {@code 0x60} = 0xe0-0x80 (must-be-3rd-byte mask). */
    public static final ByteVector SPLAT_0x60 = splat(0x60);
    /** Splat {@code 0x70} = 0xf0-0x80 (must-be-4th-byte mask). */
    public static final ByteVector SPLAT_0x70 = splat(0x70);
    /** Splat {@code 0x80} (continuation mask). */
    public static final ByteVector SPLAT_0x80 = splat(0x80);

    /** Shuffles for {@link #prev(ByteVector, int, ByteVector)}, indexed by {@code n} (1..{@link #SIZE}). */
    private static final VectorShuffle<Byte>[] PREV_SHUFFLES = buildPrevShuffles();

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static VectorShuffle<Byte>[] buildPrevShuffles() {
        VectorShuffle<Byte>[] arr = new VectorShuffle[SIZE + 1];
        for (int n = 1; n <= SIZE; n++) {
            int[] idx = new int[SIZE];
            for (int i = 0; i < SIZE; i++) {
                // result[i] = prevChunk[SIZE-n+i] for i<n (addresses the 2nd vector at SIZE+...),
                // and result[i] = this[i-n] for i>=n (addresses the 1st vector).
                idx[i] = i < n ? (SIZE + (SIZE - n + i)) : (i - n);
            }
            arr[n] = SP.shuffleFromValues(idx);
        }
        return arr;
    }

    private Simd8() {
        // no instantiation; pure static helper surface over ByteVector
    }

    /** Zero-initialized vector. */
    public static ByteVector zero() {
        return ZERO;
    }

    /** Broadcast {@code value} to every lane (port of {@code splat}). */
    public static ByteVector splat(int value) {
        return ByteVector.broadcast(SP, (byte) value);
    }

    /**
     * Load {@code SIZE} bytes from {@code segment} starting at {@code offset}.
     * Port of {@code load(const T values[32])}.
     */
    public static ByteVector load(MemorySegment segment, long offset) {
        return ByteVector.fromMemorySegment(SP, segment, offset, ByteOrder.nativeOrder());
    }

    /**
     * Load {@code SIZE} bytes from a Java array at {@code offset}. Port of
     * {@code load(const T values[])}.
     *
     * @param values the source byte array
     * @param offset the byte offset to read from (at least {@link #SIZE} bytes must remain)
     * @return the loaded vector
     */
    public static ByteVector load(byte[] values, int offset) {
        Objects.requireNonNull(values, "values");
        if (offset < 0 || values.length - offset < SIZE) {
            throw new IllegalArgumentException(
                    "load needs at least " + SIZE + " bytes from offset " + offset + ", got " + values.length);
        }
        return ByteVector.fromArray(SP, values, offset);
    }

    /**
     * Build the vectorized duplicated form of a 16-entry lookup table, ready to pass to
     * {@link #lookup16(ByteVector, ByteVector)} / {@link #lookup16HighNibble(ByteVector, ByteVector)}.
     * The 16 table entries are repeated to fill every lane of the {@link #SIZE}-lane vector
     * (matching how the C++ {@code repeat_16} duplicates a 16-byte table across the SIMD register).
     */
    public static ByteVector lookupTable(int[] table) {
        Objects.requireNonNull(table, "table");
        if (table.length != 16) {
            throw new IllegalArgumentException("lookup16 table must have 16 entries");
        }
        byte[] tableBytes = new byte[SIZE];
        for (int i = 0; i < SIZE; i++) {
            tableBytes[i] = (byte) table[i & 15];
        }
        return ByteVector.fromArray(SP, tableBytes, 0);
    }

    /** Bitwise AND. */
    public static ByteVector and(ByteVector a, ByteVector b) {
        return a.and(b);
    }

    /** Bitwise XOR. */
    public static ByteVector xor(ByteVector a, ByteVector b) {
        return a.lanewise(VectorOperators.XOR, b);
    }

    /** Bitwise {@code a & ~b} (port of {@code bit_andnot}). */
    public static ByteVector andNot(ByteVector a, ByteVector b) {
        return a.and(b.not());
    }

    /** Logical complement of each lane (port of {@code operator~} on numeric simd8). */
    public static ByteVector not(ByteVector a) {
        return a.not();
    }

    /** Bitwise OR. */
    public static ByteVector or(ByteVector a, ByteVector b) {
        return a.or(b);
    }

    /**
     * Lane-wise wrapping byte addition (port of {@code vaddq_u8} / C++ {@code simd8<uint8_t>
     * operator+}). Each lane is {@code ((a & 0xFF) + b) & 0xFF}, wrapping at 256 like the
     * C++ {@code uint8_t} arithmetic (not saturating).
     */
    public static ByteVector wrappingAdd(ByteVector a, ByteVector b) {
        return a.add(b);
    }

    /**
     * Lane-wise equality to {@code other}, returning a byte-valued vector of {@code 0xFF}
     * where equal and {@code 0x00} otherwise. <em>Not</em> a Java boolean comparison: it
     * yields a comparison mask suitable for bitwise use (port of the C++ {@code ==}).
     */
    public static ByteVector eq(ByteVector a, ByteVector b) {
        VectorMask<Byte> mask = a.compare(VectorOperators.EQ, b);
        return maskToBytes(mask);
    }

    /**
     * Unsigned {@code a > b} mask (port of {@code gt_bits}: saturated subtraction returns
     * nonzero when {@code a > b}).
     */
    public static ByteVector gtBits(ByteVector a, ByteVector b) {
        return a.lanewise(VectorOperators.SUSUB, b);
    }

    /**
     * Unsigned {@code a > b}, as a boolean-valued mask via {@code gt_bits}.
     */
    public static ByteVector gtBitsResult(ByteVector a, ByteVector b) {
        return anyBitSetResult(gtBits(a, b));
    }

    /**
     * Unsigned {@code a < b}, as a boolean-valued mask.
     */
    public static ByteVector ltBitsResult(ByteVector a, ByteVector b) {
        return gtBitsResult(b, a);
    }

    /**
     * Unsigned {@code a <= b} mask (port of {@code <=} for unsigned bytes,
     * {@code b.max_val(a) == b}).
     */
    public static ByteVector lteq(ByteVector a, ByteVector b) {
        return eq(maxVal(b, a), b);
    }

    /**
     * Unsigned {@code a >= b} mask (port of {@code >=} for unsigned bytes,
     * {@code b.min_val(a) == b}).
     */
    public static ByteVector gteq(ByteVector a, ByteVector b) {
        return eq(minVal(b, a), b);
    }

    /**
     * Lane-wise maximum (unsigned, port of {@code _mm_max_epu8} / {@code max_val}).
     */
    public static ByteVector maxVal(ByteVector a, ByteVector b) {
        return a.lanewise(VectorOperators.UMAX, b);
    }

    /**
     * Lane-wise minimum (unsigned, port of {@code _mm_min_epu8} / {@code min_val}).
     */
    public static ByteVector minVal(ByteVector a, ByteVector b) {
        return a.lanewise(VectorOperators.UMIN, b);
    }

    /** Lane-wise saturated add (port of {@code saturating_add}). */
    public static ByteVector saturatingAdd(ByteVector a, ByteVector b) {
        return a.lanewise(VectorOperators.SUADD, b);
    }

    /** Lane-wise saturated subtract (port of {@code saturating_sub}). */
    public static ByteVector saturatingSub(ByteVector a, ByteVector b) {
        return a.lanewise(VectorOperators.SUSUB, b);
    }

    /**
     * The comparison mask {@code any_bits_set()}: each lane is {@code 0xFF} if the
     * source lane is nonzero, else {@code 0x00}.
     */
    public static ByteVector anyBitSetResult(ByteVector a) {
        return maskToBytes(a.compare(VectorOperators.NE, (byte) 0));
    }

    /** True if any lane is nonzero (port of {@code any_bits_set_anywhere()}). */
    public static boolean anyBitSet(ByteVector a) {
        return a.compare(VectorOperators.NE, (byte) 0).anyTrue();
    }

    /**
     * True if no lane has its high (sign, bit 7) bit set, i.e. every byte is ASCII. The same
     * predicate as {@code toBitmask() == 0}, but obtained as a direct Boolean reduction.
     * Port of the C++ {@code simd8::is_ascii()} ({@code movemask(reg) == 0}).
     */
    public static boolean isAscii(ByteVector a) {
        return !a.compare(VectorOperators.LT, (byte) 0).anyTrue();
    }

    /** True if no lane is nonzero. */
    public static boolean bitsNotSetAnywhere(ByteVector a) {
        return !anyBitSet(a);
    }

    /** True if every lane is nonzero. */
    public static boolean allBitsSet(ByteVector a) {
        return a.compare(VectorOperators.NE, (byte) 0).allTrue();
    }

    /**
     * Compare against {@code other}, returning a packed integer bitmask with one bit per lane
     * (port of {@code simd8<bool>::to_bitmask()}). Bit {@code i} is {@code 1} where lane
     * {@code i} of {@code a} differs from {@code b}.
     *
     * <p>Returns a {@code long} so the mask is not truncated on hosts whose preferred
     * species has more than 32 lanes (e.g. AVX-512 64-lane bytes); mirrors the C++
     * {@code uint64_t} bitmask on wide (icelake) kernels.
     */
    public static long compareToBitmask(ByteVector a, ByteVector b) {
        return a.compare(VectorOperators.NE, b).toLong();
    }

    /**
     * Pack the per-lane result of {@code a == b} into an integer bitmask (each bit = one
     * lane, set where the lanes are equal). This is the {@code movemask} of the {@code cmpeq}
     * result, obtained directly from the comparison mask instead of materializing {@code 0xFF/0x00}
     * bytes first and re-comparing them. Port of {@code movemask(cmp_eq(a, b))}.
     */
    public static long eqToBitmask(ByteVector a, ByteVector b) {
        return a.compare(VectorOperators.EQ, b).toLong();
    }

    /**
     * Pack the per-lane result of {@code a == x || a == y} into one bitmask (each bit = one lane).
     *
     * <p>The two comparisons are merged into a single {@link jdk.incubator.vector.VectorMask} and
     * extracted once. That matters: there is no mask-to-GPR {@code movemask} on AArch64, so every
     * {@code VectorMask.toLong()} materializes the predicate through memory, which is the dominant
     * cost of a classification kernel — while merging masks with {@code or} stays a single register
     * operation. Two separate extractions therefore cost roughly twice as much as this one, for the
     * same information whenever the caller only needs "is this lane either of the two bytes" (the
     * stage-2 string scanner, which tests each lane for {@code '"'} or {@code '\'}).
     */
    public static long eqAnyToBitmask(ByteVector a, ByteVector x, ByteVector y) {
        return a.compare(VectorOperators.EQ, x).or(a.compare(VectorOperators.EQ, y)).toLong();
    }

    /**
     * Pack the per-lane result of unsigned {@code a <= 0x1F} into a bitmask (one bit per lane).
     * The unsigned test is done without materializing a bound vector by biasing with 0x80.
     * Small and self-contained so vector-API consumers can stay inlined.
     */
    public static long controlToBitmask(ByteVector a) {
        ByteVector biased = a.lanewise(VectorOperators.XOR, (byte) 0x80);
        return biased.compare(VectorOperators.LT, (byte) (0x20 ^ 0x80)).toLong();
    }

    /**
     * Bitwise {@code a & b} after broadcasting {@code b}, kept tiny for inlining.
     */
    public static long eqMask(ByteVector a, ByteVector s) {
        return a.compare(VectorOperators.EQ, s).toLong();
    }

    /** Pack each lane's high (sign) bit into a bitmask (used for the ASCII test without a bound). */
    public static long highBit(ByteVector a) {
        return a.compare(VectorOperators.LT, (byte) 0).toLong();
    }

    /**
     * Pack the high bit of each lane into an integer bitmask (port of
     * {@code to_bitmask()}, the {@code movemask} used for structural scans).
     *
     * <p>Returns a {@code long} (see {@link #compareToBitmask}).
     */
    public static long toBitmask(ByteVector a) {
        // movemask: one bit per lane, = high (sign) bit of each byte. A lane's MSB is set
        // exactly when its signed byte value is negative.
        return a.compare(VectorOperators.LT, (byte) 0).toLong();
    }

    /**
     * Pack the per-lane result of unsigned {@code a <= bound} into an integer bitmask (each
     * bit = one lane, set where the lane is {@code <= bound}). The same bits as
     * {@code lteq(a, splat(bound)).toBitmask()}, but obtained directly from the comparison masks
     * instead of materializing {@code 0xFF/0x00} bytes and re-deriving the mask.
     */
    public static long lteqToBitmask(ByteVector a, int bound) {
        // unsigned comparison: xor with 0x80 (bias), then signed <=
        ByteVector biased = a.lanewise(VectorOperators.XOR, (byte) 0x80);
        ByteVector biasedBound = ByteVector.broadcast(SP, (byte) (bound ^ 0x80));
        return biased.compare(VectorOperators.LT, biasedBound)
                .or(biased.compare(VectorOperators.EQ, biasedBound)).toLong();
    }

    /**
     * Shift each lane left by {@code n} bits, masking to 8 bits (port of {@code shl<N>}).
     */
    public static ByteVector shl(ByteVector a, int n) {
        return a.lanewise(VectorOperators.LSHL, (byte) n);
    }

    /** Shift each lane right {@code n} bits, clearing high bits (port of {@code shr<N>}). */
    public static ByteVector shr(ByteVector a, int n) {
        return a.lanewise(VectorOperators.LSHR, (byte) n);
    }

    /**
     * Extract a single bit {@code n} (0..7) of each byte and pack into a bitmask (port of
     * {@code get_bit<N>()}).
     */
    public static long getBitBitmask(ByteVector a, int n) {
        if (n < 0 || n > 7) {
            throw new IllegalArgumentException("bit index must be in 0..7, got " + n);
        }
        // Port of get_bit<N>(): shift bit N up to the byte's MSB, then movemask its
        // high (sign) bit. (shift left by 7-n keeps the bit within the byte for n in 0..7)
        ByteVector shifted = shl(a, 7 - n);
        return shifted.compare(VectorOperators.LT, (byte) 0).toLong();
    }

    /**
     * Byte-wise table lookup over 16 possible input values, taking a precomputed duplicate of
     * the 16-entry table (see {@link #lookupTable(int[])}). The low nibble of each source lane
     * selects an entry, mirroring {@code _mm256_shuffle_epi8}. Precomputing the table vector
     * avoids rebuilding it on every lookup. Port of {@code vqtbl1q_u8(table, byte & 0xF)}.
     *
     * @param tableVec the duplicated 16-entry table vector
     * @param source   the source vector whose low nibble selects the entry
     */
    public static ByteVector lookup16(ByteVector tableVec, ByteVector source) {
        Objects.requireNonNull(tableVec, "tableVec");
        // low nibble of each source lane is the shuffle index (0..15)
        return tableVec.rearrange(source.and((byte) 15).toShuffle());
    }

    /**
     * Byte-wise table lookup keyed by the <em>high nibble</em> of each source lane, taking a
     * precomputed duplicate of the 16-entry table (see {@link #lookupTable(int[])}). The shuffle
     * index for each output lane is {@code (source >> 4) & 0xf} (high nibble), unlike
     * {@link #lookup16(ByteVector, ByteVector)} which keys on the low nibble.
     */
    public static ByteVector lookup16HighNibble(ByteVector tableVec, ByteVector source) {
        Objects.requireNonNull(tableVec, "tableVec");
        // high nibble of each source lane is the shuffle index (0..15)
        ByteVector index = source.lanewise(VectorOperators.LSHR, (byte) 4).and((byte) 15);
        return tableVec.rearrange(index.toShuffle());
    }

    /**
     * Lane alignment across a chunk boundary: the result shifts {@code curr} right by
     * {@code n} lanes, back-filling the top {@code n} lanes from the tail of
     * {@code prevChunk}. Port of {@code prev<N>(const simd8 prev_chunk)}
     * ({@code _mm_alignr_epi8(curr, prev_chunk, SIZE - N)}).
     *
     * <p>For N=1 the result is {@code [prevChunk[SIZE-1], curr[0], ..., curr[SIZE-2]]}.
     *
     * @param curr      the current chunk
     * @param n         how many lanes to shift {@code curr} right (1..{@link #SIZE})
     * @param prevChunk the preceding chunk, whose trailing {@code n} bytes fill the gap
     * @return the aligned vector
     */
    public static ByteVector prev(ByteVector curr, int n, ByteVector prevChunk) {
        if (n < 1 || n > SIZE) {
            throw new IllegalArgumentException("prev shift must be in 1.." + SIZE + ", got " + n);
        }
        Objects.requireNonNull(prevChunk, "prevChunk");
        // Lane-wise alignment of curr and prevChunk (port of _mm_alignr_epi8 / vextq_u8): a single
        // two-vector rearrange with a precomputed shuffle. No allocation.
        return curr.rearrange(PREV_SHUFFLES[n], prevChunk);
    }

    /** Store the bytes into {@code segment} starting at {@code offset}. */
    public static void store(ByteVector a, MemorySegment segment, long offset) {
        a.intoMemorySegment(segment, offset, ByteOrder.nativeOrder());
    }

    /**
     * Compress the lanes, keeping only the lanes for which {@code mask} is set and packing them
     * contiguously into the low lanes (remaining high lanes are zero).
     *
     * <p>Port of the C++ {@code simd8::compress}: in simdjson this gathers the non-whitespace
     * bytes of a JSON block in parallel (both the westmere {@code _mm_shuffle_epi8}-based
     * "pruned" compressor and the raw ISAs' {@code vpcompressb} are expressed as the Vector
     * API {@code compress} operation). Unlike the C++ form, which also returns a count, we
     * return the compacted vector; the number of kept bytes is the mask's trueCount.
     *
     * @param a    the source vector
     * @param mask lanes to keep ({@code true})
     * @return a vector with the kept lanes packed into the low positions
     */
    public static ByteVector compress(ByteVector a, VectorMask<Byte> mask) {
        Objects.requireNonNull(mask, "mask");
        return a.compress(mask);
    }

    /**
     * Write the byte-positions {@code 0..63} selected by {@code mask}, plus {@code base}, into
     * {@code out} at {@code outOffset} as 32-bit ints. Vector API form of the C++ icelake
     * {@code bit_indexer::write} ({@code _mm512_maskz_compress_epi8} + {@code vpmovzxbd}). Writes
     * in whole 16-int (64-byte) stores; lanes past the popcount receive a non-structural value and
     * must be covered by spare buffer slots. Returns the number of indexes written.
     */
    public static int writeCompressedIndexes(ByteVector source, long mask, long base,
                                             MemorySegment out, long outOffset) {
        VectorMask<Byte> keep = VectorMask.fromLong(SP, mask);
        ByteVector packed = source.compress(keep);
        int count = (int) keep.trueCount();
        IntVector v0 = (IntVector) packed.convertShape(VectorOperators.ZERO_EXTEND_B2I, INT_16, 0);
        v0.add((int) base).intoMemorySegment(out, outOffset, ByteOrder.nativeOrder());
        if (count > 16) {
            IntVector v1 = (IntVector) packed.convertShape(VectorOperators.ZERO_EXTEND_B2I, INT_16, 1);
            v1.add((int) base).intoMemorySegment(out, outOffset + 64, ByteOrder.nativeOrder());
            if (count > 32) {
                IntVector v2 = (IntVector) packed.convertShape(VectorOperators.ZERO_EXTEND_B2I, INT_16, 2);
                v2.add((int) base).intoMemorySegment(out, outOffset + 128, ByteOrder.nativeOrder());
                if (count > 48) {
                    IntVector v3 = (IntVector) packed.convertShape(VectorOperators.ZERO_EXTEND_B2I, INT_16, 3);
                    v3.add((int) base).intoMemorySegment(out, outOffset + 192, ByteOrder.nativeOrder());
                }
            }
        }
        return count;
    }

    /**
     * The Vector API species backing this helper surface.
     */
    public static VectorSpecies<Byte> species() {
        return SP;
    }

    /** The 16-lane int species used by the compress-based index write. */
    private static final VectorSpecies<Integer> INT_16 = IntVector.SPECIES_512;

    private static ByteVector maskToBytes(VectorMask<Byte> mask) {
        // blend() sets each masked lane to 0xFF and each unmasked lane to 0x00
        return ByteVector.zero(mask.vectorSpecies()).blend((byte) 0xFF, mask);
    }
}