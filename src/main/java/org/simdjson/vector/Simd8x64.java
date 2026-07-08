package org.simdjson.vector;

import jdk.incubator.vector.VectorMask;

import java.lang.foreign.MemorySegment;
import java.util.Objects;

/**
 * A 64-byte SIMD block aggregate of {@link Simd8} chunks, the Vector API analog of the
 * C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::simd8x64<uint8_t>} type
 * ({@code simd.h}).
 *
 * <p>In C++ a 64-byte block is processed as {@code NUM_CHUNKS = 64 / sizeof(simd8)}
 * registers: 4 chunks of 16 bytes (128-bit, e.g. {@code arm64}), 2 chunks of 32 bytes
 * (256-bit, e.g. {@code haswell}) or 1 chunk of 64 bytes (512-bit, e.g.
 * {@code icelake}). This port mirrors that exactly, adapting
 * {@code NUM_CHUNKS = 64 / Simd8.SIZE} to whatever the host's preferred lane count is.
 *
 * <p>Block-level operations mirror the C++ surface used by the stage-1 scanners:
 * load/store a whole 64-byte block, {@code reduce_or}, a concatenated
 * {@code to_bitmask} of all chunks, and per-block comparison predicates that return a
 * packed 64-bit bitmask (one bit per byte of the block).
 *
 * <p>This is the block unit that {@code org.simdjson.vector.DomParserImpl} stage-1 will
 * sweep over the input in 64-byte steps.
 */
public final class Simd8x64 {

    /** The number of bytes per block: 64. */
    public static final int BLOCK_SIZE = 64;

    /** The number of {@link Simd8} chunks in one 64-byte block (4 on a 16-byte species). */
    public static final int NUM_CHUNKS = BLOCK_SIZE / Simd8.SIZE;

    private final Simd8[] chunks;

    private Simd8x64(Simd8[] chunks) {
        this.chunks = chunks;
    }

    /**
     * Create a block from the given chunks. The number of chunks must equal
     * {@link #NUM_CHUNKS}.
     *
     * @param chunks the chunks, in order, covering byte offsets {@code [0, 64)}
     */
    public static Simd8x64 of(Simd8... chunks) {
        Objects.requireNonNull(chunks, "chunks");
        if (chunks.length != NUM_CHUNKS) {
            throw new IllegalArgumentException("expected " + NUM_CHUNKS + " chunks for a 64-byte block, got " + chunks.length);
        }
        Simd8[] copy = new Simd8[chunks.length];
        System.arraycopy(chunks, 0, copy, 0, chunks.length);
        return new Simd8x64(copy);
    }

    /**
     * Load a full 64-byte block from {@code segment} starting at {@code offset}.
     *
     * @param segment the source segment, readable for at least 64 bytes at {@code offset}
     * @param offset  the byte offset of the start of the block
     * @return the loaded block
     */
    public static Simd8x64 load(MemorySegment segment, long offset) {
        Simd8[] chunks = new Simd8[NUM_CHUNKS];
        for (int i = 0; i < NUM_CHUNKS; i++) {
            chunks[i] = Simd8.load(segment, offset + (long) i * Simd8.SIZE);
        }
        return new Simd8x64(chunks);
    }

    /**
     * The chunk at byte-group index {@code i} (covers bytes
     * {@code [i*Simd8.SIZE, (i+1)*Simd8.SIZE)}).
     */
    public Simd8 chunk(int i) {
        if (i < 0 || i >= NUM_CHUNKS) {
            throw new IndexOutOfBoundsException("chunk index " + i + " out of range 0.." + (NUM_CHUNKS - 1));
        }
        return chunks[i];
    }

    /**
     * Store the full 64-byte block into {@code segment} starting at {@code offset}.
     */
    public void store(MemorySegment segment, long offset) {
        for (int i = 0; i < NUM_CHUNKS; i++) {
            chunks[i].store(segment, offset + (long) i * Simd8.SIZE);
        }
    }

    /**
     * The total number of bytes in this block ({@link #BLOCK_SIZE}).
     */
    public int byteSize() {
        return BLOCK_SIZE;
    }

    /**
     * Whether every lane across all chunks is nonzero.
     */
    public boolean allBitsSet() {
        for (Simd8 c : chunks) {
            if (!c.allBitsSet()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether any lane across all chunks is nonzero.
     */
    public boolean anyBitSet() {
        for (Simd8 c : chunks) {
            if (c.anyBitSet()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The value-safe OR of every chunk into a single {@link Simd8} (port of
     * {@code reduce_or}).
     */
    public Simd8 reduceOr() {
        Simd8 acc = chunks[0];
        for (int i = 1; i < NUM_CHUNKS; i++) {
            acc = acc.or(chunks[i]);
        }
        return acc;
    }

    /**
     * Whether every byte in the block is ASCII (no high bit set). Port of the C++
     * {@code simd8x64::is_ascii()}, which reduces the chunks together and tests the combined
     * vector via {@link Simd8#isAscii()} ({@code reduce_or().is_ascii()}). A direct Boolean
     * reduction, unlike {@code reduceOr().toBitmask() == 0}, which materializes the mask into a
     * scalar long just to test it for zero.
     */
    public boolean isAscii() {
        return reduceOr().isAscii();
    }

    /**
     * Pack the high bit of each lane of every chunk into a 64-bit bitmask. Bit {@code n}
     * of the result corresponds to byte {@code n} of the block (port of the C++
     * {@code simd8x64::to_bitmask()}, which concatenates per-chunk bitmasks).
     */
    public long toBitmask() {
        long mask = 0;
        for (int i = 0; i < NUM_CHUNKS; i++) {
            mask |= chunks[i].toBitmask() << (i * Simd8.SIZE);
        }
        return mask;
    }

    /**
     * Per-block OR with a mask: returns a block whose lanes are {@code chunk | mask}
     * (port of {@code bit_or}, taking a precomputed {@link Simd8} splat so the caller can
     * pass a {@code SPLAT_*} constant).
     */
    public Simd8x64 bitOr(Simd8 mask) {
        Simd8[] out = new Simd8[NUM_CHUNKS];
        for (int i = 0; i < NUM_CHUNKS; i++) {
            out[i] = chunks[i].or(mask);
        }
        return new Simd8x64(out);
    }

    /**
     * Produce a 64-bit bitmask where bit {@code n} is set iff byte {@code n} of this
     * block equals the given mask value. Takes a precomputed {@link Simd8} splat so the
     * per-chunk comparison reuses one register (the caller passes a {@code SPLAT_*}
     * constant). Port of {@code eq(const T m) -> uint64_t}.
     */
    public long eq(Simd8 m) {
        long mask = 0;
        for (int i = 0; i < NUM_CHUNKS; i++) {
            mask |= chunks[i].eqToBitmask(m) << (i * Simd8.SIZE);
        }
        return mask;
    }

    /**
     * Produce a 64-bit bitmask where bit {@code n} is set iff byte {@code n} of this
     * block equals the byte {@code n} of {@code other}. Port of
     * {@code eq(const simd8x64 &other) -> uint64_t}.
     */
    public long eq(Simd8x64 other) {
        Objects.requireNonNull(other, "other");
        long mask = 0;
        for (int i = 0; i < NUM_CHUNKS; i++) {
            // chunks[i].eqToBitmask(other.chunks[i]) marks precisely the equal bytes of this
            // chunk, as a direct movemask of the cmpeq (no 0xFF/0x00 intermediate).
            mask |= chunks[i].eqToBitmask(other.chunks[i]) << (i * Simd8.SIZE);
        }
        return mask;
    }

    /**
     * Produce a 64-bit bitmask where bit {@code n} is set iff byte {@code n} of the block
     * is unsigned {@code <= m}. Port of {@code lteq(const T m) -> uint64_t}.
     */
    public long lteq(int m) {
        long mask = 0;
        for (int i = 0; i < NUM_CHUNKS; i++) {
            mask |= chunks[i].lteqToBitmask(m) << (i * Simd8.SIZE);
        }
        return mask;
    }

    /**
     * Compress this 64-byte block: keep the bytes for which the corresponding bit in
     * {@code mask} is <em>clear</em> ({@code 0}) and write them contiguously to
     * {@code output} starting at {@code outputOffset}.
     *
     * <p>1:1 port of the C++ {@code simd8x64::compress(uint64_t mask, T* output)}: the mask
     * is interpreted as a 64-bit bitset where bit {@code n} corresponds to byte {@code n}, a
     * set bit means <em>drop</em> that byte, and the surviving bytes are packed into the low
     * lanes of a 64-byte result. The stage-1 minifier feeds it {@code block.whitespace()} so
     * that insignificant whitespace is removed while strings and structure are preserved.
     *
     * @param mask the 64-bit drop-mask (bit {@code n} set drops byte {@code n})
     * @param output the destination segment, writable for at least the number of kept bytes
     * @param outputOffset the byte offset into {@code output} at which to begin writing
     * @return the number of bytes written (the number of kept bytes)
     */
    public int compress(long mask, MemorySegment output, long outputOffset) {
        int running = (int) outputOffset;
        int total = 0;
        for (int i = 0; i < NUM_CHUNKS; i++) {
            int shift = i * Simd8.SIZE;
            long chunkMask = (mask >>> shift) & CHUNK_MASK;
            VectorMask<Byte> keep = VectorMask.fromLong(Simd8.species(), ~chunkMask & CHUNK_MASK);
            chunks[i].compress(keep).store(output, running);
            int kept = Simd8.SIZE - Long.bitCount(chunkMask);
            total += kept;
            running += kept;
        }
        return total;
    }

    /** A mask with bits {@code 0..Simd8.SIZE-1} set (the per-chunk bit width). */
    private static final long CHUNK_MASK = Simd8.SIZE == 64 ? -1L : (1L << Simd8.SIZE) - 1;
}