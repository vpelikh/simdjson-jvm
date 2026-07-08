package org.simdjson.vector;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorShuffle;
import jdk.incubator.vector.VectorSpecies;

import java.lang.foreign.MemorySegment;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * A byte-level SIMD wrapper around {@link ByteVector}, the Vector API analog of the
 * C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::simd8<uint8_t>} type
 * ({@code simd.h}).
 *
 * <p>This is the "shim layer" that isolates the SIMD kernel: the {@code vector.DomParserImpl}
 * operates on {@code Simd8} values built over the raw {@code MemorySegment} bytes.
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

    private static final Simd8 ZERO = new Simd8(ByteVector.broadcast(ByteVector.SPECIES_PREFERRED, (byte) 0));

    /** Splat {@code 0x0F} (low-nibble mask, UTF-8 check). */
    public static final Simd8 SPLAT_0x0F = splatRaw(0x0F);
    /** Splat {@code '"'} ({@code 0x22}, string quote scan). */
    public static final Simd8 SPLAT_QUOTE = splatRaw('"');
    /** Splat {@code '\\'} ({@code 0x5C}, escape scan). */
    public static final Simd8 SPLAT_BACKSLASH = splatRaw('\\');
    /** Splat {@code 3} (the arm64 classify {@code (byte+3)} offset). */
    public static final Simd8 SPLAT_3 = splatRaw(3);
    /** Splat {@code 0x20} (space, haswell classify curlify). */
    public static final Simd8 SPLAT_0x20 = splatRaw(0x20);
    /** Splat {@code 0x60} = 0xe0-0x80 (must-be-3rd-byte mask). */
    public static final Simd8 SPLAT_0x60 = splatRaw(0x60);
    /** Splat {@code 0x70} = 0xf0-0x80 (must-be-4th-byte mask). */
    public static final Simd8 SPLAT_0x70 = splatRaw(0x70);
    /** Splat {@code 0x80} (continuation mask). */
    public static final Simd8 SPLAT_0x80 = splatRaw(0x80);

    /** Shuffles for {@link #prev(int, Simd8)}, indexed by {@code n} (1..{@link #SIZE}). */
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
            arr[n] = species().shuffleFromValues(idx);
        }
        return arr;
    }

    private final ByteVector value;

    private Simd8(ByteVector value) {
        this.value = value;
    }

    /**
     * The underlying {@link ByteVector}. Exposed for backends that need the raw register.
     */
    public ByteVector vector() {
        return value;
    }

    /**
     * Zero-initialized vector.
     */
    public static Simd8 zero() {
        return ZERO;
    }

    /**
     * Broadcast {@code value} to every lane (port of {@code splat}).
     */
    public static Simd8 splat(int value) {
        return splatRaw(value);
    }

    /** Build a splat without consulting any cache (used by the {@code SPLAT_*} constants). */
    private static Simd8 splatRaw(int value) {
        return new Simd8(ByteVector.broadcast(species(), (byte) value));
    }

    /**
     * Load {@code SIZE} bytes from {@code segment} starting at {@code offset}.
     * Port of {@code load(const T values[32])}.
     */
    public static Simd8 load(MemorySegment segment, long offset) {
        return new Simd8(ByteVector.fromMemorySegment(species(), segment, offset, ByteOrder.nativeOrder()));
    }

    /** Bitwise OR. */
    public Simd8 or(Simd8 other) {
        return new Simd8(value.or(vectorOf(other)));
    }

    /**
     * Lane-wise wrapping byte addition (port of {@code vaddq_u8} / C++ {@code simd8<uint8_t>
     * operator+}). Each lane is {@code ((this & 0xFF) + other) & 0xFF}, wrapping at 256 like the
     * C++ {@code uint8_t} arithmetic (not saturating).
     *
     * @param other the operand to add lane-wise
     * @return the wrapped per-lane sum
     */
    public Simd8 wrappingAdd(Simd8 other) {
        return new Simd8(value.add(vectorOf(other)));
    }

    /**
     * Byte-wise table lookup keyed by the <em>high nibble</em> of each source lane, taking a
     * precomputed duplicate of the 16-entry table (see {@link #lookupTable(int[])}). The shuffle
     * index for each output lane is {@code (source >> 4) & 0xf} (high nibble), unlike
     * {@link #lookup16(ByteVector)} which keys on the low nibble. Mirror of {@code vqtbl1q_u8(table,
     * (lane+3)>>4)} when the caller has applied the {@code +3} wrapping add.
     */
    public Simd8 lookup16HighNibble(ByteVector tableVec) {
        Objects.requireNonNull(tableVec, "tableVec");
        // high nibble of each source lane is the shuffle index (0..15)
        ByteVector index = value.lanewise(VectorOperators.LSHR, (byte) 4).and((byte) 15);
        return new Simd8(tableVec.rearrange(index.toShuffle()));
    }

    /**
     * Build the vectorized duplicated form of a 16-entry lookup table, ready to pass to
     * {@link #lookup16(ByteVector)} / {@link #lookup16HighNibble(ByteVector)}. The 16 table
     * entries are repeated to fill every lane of the {@link #SIZE}-lane vector (matching how the
     * C++ {@code repeat_16} duplicates a 16-byte table across the SIMD register).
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
        return ByteVector.fromArray(species(), tableBytes, 0);
    }

    /** Bitwise AND. */
    public Simd8 and(Simd8 other) {
        return new Simd8(value.and(vectorOf(other)));
    }

    /** Bitwise XOR. */
    public Simd8 xor(Simd8 other) {
        return new Simd8(value.lanewise(VectorOperators.XOR, vectorOf(other)));
    }

    /** Bitwise {@code this & ~other} (port of {@code bit_andnot}). */
    public Simd8 andNot(Simd8 other) {
        return new Simd8(value.and(vectorOf(other).not()));
    }

    /**
     * Lane-wise equality to {@code other}, returning a byte-valued vector of {@code 0xFF}
     * where equal and {@code 0x00} otherwise. <em>Not</em> a Java boolean comparison: it
     * yields a comparison mask suitable for bitwise use (port of the C++ {@code ==}).
     */
    public Simd8 eq(Simd8 other) {
        VectorMask<Byte> mask = value.compare(VectorOperators.EQ, vectorOf(other));
        return maskToBytes(mask);
    }

    /**
     * Lane-wise less-than-or-equal to a scalar splat (port of {@code <=} for an unsigned
     * byte). Returns {@code 0xFF}/{@code 0x00} lanes.
     */
    public Simd8 lteqByte(int bound) {
        // unsigned comparison: xor with 0x80 (bias), then signed <=
        ByteVector biased = value.lanewise(VectorOperators.XOR, (byte) 0x80);
        ByteVector biasedBound = ByteVector.broadcast(species(), (byte) (bound ^ 0x80));
        return maskToBytes(biased.compare(VectorOperators.LT, biasedBound)
                .or(biased.compare(VectorOperators.EQ, biasedBound)));
    }

    /**
     * Pack the per-lane result of unsigned {@code this <= bound} into an integer bitmask (each
     * bit = one lane, set where the lane is {@code <= bound}). The same bits as
     * {@code lteqByte(bound).toBitmask()}, but obtained directly from the comparison masks
     * instead of materializing {@code 0xFF/0x00} bytes and re-deriving the mask. Skips that
     * round-trip on the hot path (e.g. the stage-1 unescaped-control-character check).
     */
    public long lteqToBitmask(int bound) {
        // unsigned comparison: xor with 0x80 (bias), then signed <=
        ByteVector biased = value.lanewise(VectorOperators.XOR, (byte) 0x80);
        ByteVector biasedBound = ByteVector.broadcast(species(), (byte) (bound ^ 0x80));
        return biased.compare(VectorOperators.LT, biasedBound)
                .or(biased.compare(VectorOperators.EQ, biasedBound)).toLong();
    }

    /**
     * Unsigned greater-than detectable via {@link #anyBitSet()}, used by stage-1
     * classification. Port of {@code gt_bits}: saturated subtraction returns nonzero
     * when {@code this > other}.
     */
    public Simd8 gtBits(Simd8 other) {
        return new Simd8(value.lanewise(VectorOperators.SUSUB, vectorOf(other)));
    }

    /**
     * Unsigned {@code this <= other} mask (port of {@code <=} for unsigned bytes,
     * {@code other.max_val(*this) == other}).
     *
     * @param other the vector to compare against
     * @return a mask of {@code 0xFF}/{@code 0x00} lanes where {@code this <= other}
     */
    public Simd8 lteq(Simd8 other) {
        return other.maxVal(this).eq(other);
    }

    /**
     * Unsigned {@code this >= other} mask (port of {@code >=} for unsigned bytes,
     * {@code other.min_val(*this) == other}).
     *
     * @param other the vector to compare against
     * @return a mask of {@code 0xFF}/{@code 0x00} lanes where {@code this >= other}
     */
    public Simd8 gteq(Simd8 other) {
        return other.minVal(this).eq(other);
    }

    /**
     * Unsigned {@code this > other}, as a boolean-valued mask via {@code gt_bits}.
     *
     * @param other the vector to compare against
     * @return a mask of {@code 0xFF}/{@code 0x00} lanes where {@code this > other}
     */
    public Simd8 gtBitsResult(Simd8 other) {
        return gtBits(other).anyBitSetResult();
    }

    /**
     * Unsigned {@code this < other}, as a boolean-valued mask.
     *
     * @param other the vector to compare against
     * @return a mask of {@code 0xFF}/{@code 0x00} lanes where {@code this < other}
     */
    public Simd8 ltBitsResult(Simd8 other) {
        return other.gtBitsResult(this);
    }

    /**
     * Lane-wise maximum (unsigned, port of {@code _mm_max_epu8} / {@code max_val}).
     *
     * @param other the vector to compare against
     * @return a vector of the lane-wise unsigned maximums
     */
    public Simd8 maxVal(Simd8 other) {
        return new Simd8(value.lanewise(VectorOperators.UMAX, vectorOf(other)));
    }

    /**
     * Lane-wise minimum (unsigned, port of {@code _mm_min_epu8} / {@code min_val}).
     *
     * @param other the vector to compare against
     * @return a vector of the lane-wise unsigned minimums
     */
    public Simd8 minVal(Simd8 other) {
        return new Simd8(value.lanewise(VectorOperators.UMIN, vectorOf(other)));
    }

    /** Lane-wise saturated add (port of {@code saturating_add}). */
    public Simd8 saturatingAdd(Simd8 other) {
        return new Simd8(value.lanewise(VectorOperators.SUADD, vectorOf(other)));
    }

    /** Lane-wise saturated subtract (port of {@code saturating_sub}). */
    public Simd8 saturatingSub(Simd8 other) {
        return new Simd8(value.lanewise(VectorOperators.SUSUB, vectorOf(other)));
    }

    /**
     * Logical complement of each lane (port of {@code operator~} on numeric simd8,
     * which XORs with {@code 0xFF}).
     */
    public Simd8 not() {
        return new Simd8(value.not());
    }

    /**
     * The comparison mask {@code any_bits_set()}: each lane is {@code 0xFF} if the
     * source lane is nonzero, else {@code 0x00}.
     */
    public Simd8 anyBitSetResult() {
        return maskToBytes(value.compare(VectorOperators.NE, (byte) 0));
    }

    /** True if any lane is nonzero (port of {@code any_bits_set_anywhere()}). */
    public boolean anyBitSet() {
        return value.compare(VectorOperators.NE, (byte) 0).anyTrue();
    }

    /**
     * True if no lane has its high (sign, bit 7) bit set, i.e. every byte is ASCII. The same
     * predicate as {@code toBitmask() == 0}, but obtained as a direct Boolean reduction
     * ({@code !compare(LT,0).anyTrue()}) instead of materializing the mask into a scalar long via
     * {@code compare(LT,0).toLong() == 0}. Port of the C++ {@code simd8::is_ascii()}
     * ({@code movemask(reg) == 0}).
     */
    public boolean isAscii() {
        return !value.compare(VectorOperators.LT, (byte) 0).anyTrue();
    }

    /** True if no lane is nonzero. */
    public boolean bitsNotSetAnywhere() {
        return !anyBitSet();
    }

    /** True if every lane is nonzero. */
    public boolean allBitsSet() {
        return value.compare(VectorOperators.NE, (byte) 0).allTrue();
    }

    /**
     * Compare this vector against {@code other}, returning a packed integer bitmask with
     * one bit per lane (port of {@code simd8<bool>::to_bitmask()}). Bit {@code i} is
     * {@code 1} where lane {@code i} of {@code this} differs from {@code other}.
     *
     * <p>Returns a {@code long} so the mask is not truncated on hosts whose preferred
     * species has more than 32 lanes (e.g. AVX-512 64-lane bytes); mirrors the C++
     * {@code uint64_t} bitmask on wide (icelake) kernels.
     */
    public long compareToBitmask(Simd8 other) {
        return value.compare(VectorOperators.NE, vectorOf(other)).toLong();
    }

    /**
     * Pack the per-lane result of {@code this == other} into an integer bitmask (each bit = one
     * lane, set where the lanes are equal). This is the {@code movemask} of the {@code cmpeq}
     * result — the same bits as {@code eq(other).toBitmask()}, but obtained directly from the
     * comparison mask instead of materializing {@code 0xFF/0x00} bytes first and re-comparing
     * them ({@code EQ -> blend -> LT(0) -> toLong}). Avoiding that round-trip is several times
     * faster on the hot {@code backslash_and_quote} scan path, which needs exactly this mask.
     *
     * <p>Port of {@code movemask(cmp_eq(a, b))}.
     */
    public long eqToBitmask(Simd8 other) {
        return value.compare(VectorOperators.EQ, vectorOf(other)).toLong();
    }

    /**
     * Pack the high bit of each lane into an integer bitmask (port of
     * {@code to_bitmask()}, the {@code movemask} used for structural scans).
     *
     * <p>Returns a {@code long} (see {@link #compareToBitmask}).
     */
    public long toBitmask() {
        // movemask: one bit per lane, = high (sign) bit of each byte. A lane's MSB is set
        // exactly when its signed byte value is negative.
        return value.compare(VectorOperators.LT, (byte) 0).toLong();
    }

    /**
     * Shift each lane left by {@code n} bits, masking to 8 bits (port of {@code shl<N>}).
     */
    public Simd8 shl(int n) {
        return new Simd8(value.lanewise(VectorOperators.LSHL, (byte) n));
    }

    /** Shift each lane right {@code n} bits, clearing high bits (port of {@code shr<N>}). */
    public Simd8 shr(int n) {
        return new Simd8(value.lanewise(VectorOperators.LSHR, (byte) n));
    }

    /**
     * Extract a single bit {@code n} (0..7) of each byte and pack into a bitmask (port of
     * {@code get_bit<N>()}).
     */
    public long getBitBitmask(int n) {
        if (n < 0 || n > 7) {
            throw new IllegalArgumentException("bit index must be in 0..7, got " + n);
        }
        // Port of get_bit<N>(): shift bit N up to the byte's MSB, then movemask its
        // high (sign) bit. (shift left by 7-n keeps the bit within the byte for n in 0..7)
        ByteVector shifted = shl(7 - n).vector();
        return shifted.compare(VectorOperators.LT, (byte) 0).toLong();
    }

    /**
     * Byte-wise table lookup over 16 possible input values, taking a precomputed duplicate of
     * the 16-entry table (see {@link #lookupTable(int[])}). The low nibble of each lane selects
     * an entry, mirroring {@code _mm256_shuffle_epi8}. Precomputing the table vector avoids
     * rebuilding it on every lookup.
     */
    public Simd8 lookup16(ByteVector tableVec) {
        Objects.requireNonNull(tableVec, "tableVec");
        // low nibble of each source lane is the shuffle index (0..15)
        return new Simd8(tableVec.rearrange(value.and((byte) 15).toShuffle()));
    }

    /**
     * Load {@code SIZE} bytes from a Java array. Port of {@code load(const T values[])}.
     *
     * @param values the source byte array, read from index 0 (at least {@link #SIZE} long)
     * @return the loaded vector
     */
    public static Simd8 fromArray(byte[] values) {
        Objects.requireNonNull(values, "values");
        if (values.length < SIZE) {
            throw new IllegalArgumentException("fromArray needs at least " + SIZE + " bytes, got " + values.length);
        }
        return new Simd8(ByteVector.fromArray(species(), values, 0));
    }

    /**
     * Lane alignment across a chunk boundary: the result shifts {@code this} right by
     * {@code n} lanes, back-filling the top {@code n} lanes from the tail of
     * {@code prevChunk}. Port of {@code prev<N>(const simd8 prev_chunk)}
     * ({@code _mm_alignr_epi8(this, prev_chunk, SIZE - N)}).
     *
     * <p>For N=1 the result is {@code [prevChunk[SIZE-1], this[0], ..., this[SIZE-2]]}.
     *
     * @param n         how many lanes to shift {@code this} right (1..{@link #SIZE})
     * @param prevChunk the preceding chunk, whose trailing {@code n} bytes fill the gap
     * @return the aligned vector
     */
    public Simd8 prev(int n, Simd8 prevChunk) {
        if (n < 1 || n > SIZE) {
            throw new IllegalArgumentException("prev shift must be in 1.." + SIZE + ", got " + n);
        }
        Objects.requireNonNull(prevChunk, "prevChunk");
        // Lane-wise alignment of this and prevChunk (port of _mm_alignr_epi8 / vextq_u8): a single
        // two-vector rearrange with a precomputed shuffle. No array allocation.
        return new Simd8(value.rearrange(PREV_SHUFFLES[n], prevChunk.value));
    }

    /** Store the bytes into {@code segment} starting at {@code offset}. */
    public void store(MemorySegment segment, long offset) {
        value.intoMemorySegment(segment, offset, ByteOrder.nativeOrder());
    }

    /**
     * Compress the lanes of this vector, keeping only the lanes for which {@code mask} is
     * set and packing them contiguously into the low lanes (remaining high lanes are zero).
     *
     * <p>Port of the C++ {@code simd8::compress}: in simdjson this gathers the non-whitespace
     * bytes of a JSON block in parallel (both the westmere {@code _mm_shuffle_epi8}-based
     * "pruned" compressor and the raw ISAs' {@code vpcompressb} are expressed as the Vector
     * API {@code compress} operation). Unlike the C++ form, which also returns a count, we
     * return the compacted vector; the number of kept bytes is the mask's trueCount.
     *
     * @param mask lanes to keep ({@code true})
     * @return a vector with the kept lanes packed into the low positions
     */
    public Simd8 compress(VectorMask<Byte> mask) {
        Objects.requireNonNull(mask, "mask");
        return new Simd8(value.compress(mask));
    }

    /** Number of bytes in this vector ({@link #SIZE}). */
    public int size() {
        return SIZE;
    }

    /**
     * The Vector API species backing this {@code Simd8}.
     */
    public static VectorSpecies<Byte> species() {
        return ByteVector.SPECIES_PREFERRED;
    }

    private static Simd8 maskToBytes(VectorMask<Byte> mask) {
        // blend() sets each masked lane to 0xFF and each unmasked lane to 0x00
        return new Simd8(ByteVector.zero(mask.vectorSpecies()).blend((byte) 0xFF, mask));
    }

    private static ByteVector vectorOf(Simd8 other) {
        return Objects.requireNonNull(other, "other").value;
    }
}