package org.simdjson.generic.stage2;

import org.simdjson.vector.Simd8;

import jdk.incubator.vector.ByteVector;

import java.lang.foreign.MemorySegment;

/**
 * The SIMD {@code backslash_and_quote} string scanner: finds the first backslash and quote in a
 * chunk of the string body, copying the chunk into the destination. Port of the C++ per-architecture
 * {@code backslash_and_quote} in {@code *stringparsing_defs.h}.
 *
 * <p>The scanner adapts to the host SIMD lane width ({@link Simd8#SIZE}) and reproduces each
 * architecture's {@code BYTES_PROCESSED} (arm64/westmere/haswell = 32, icelake = 64). It implements
 * the {@link #scan} contract used by {@link StringParsing#parseString}.
 *
 * <p>Because the {@link StringParsing} loop uses at most one index per iteration (the quote
 * position when a quote comes first, the backslash position otherwise), {@link #scan} returns a
 * single {@code long} carrying the action plus that one index ({@code action | (index << 2)}).
 * This keeps the hot loop allocation-free and object-free: the parse loop itself decides what to
 * do based on the action, mirroring the C++ {@code has_quote_first}/{@code has_backslash} branch
 * structure.
 */
public final class BackslashAndQuote {

    /**
     * {@link #scan} action: no backslash and no first quote in the scanned chunk.
     */
    public static final int ACTION_NONE = 0;
    /** {@link #scan} action: a backslash is the first special character (index is its position). */
    public static final int ACTION_BACKSLASH = 1;
    /** {@link #scan} action: a quote is the first special character (index is its position). */
    public static final int ACTION_QUOTE_FIRST = 2;

    /** The action stored in the low 2 bits of a {@link #scan} result. */
    public static int action(long r) {
        return (int) (r & 3L);
    }

    /** The index stored above the low 2 bits of a {@link #scan} result. */
    public static int index(long r) {
        return (int) (r >>> 2);
    }

    /** How many source bytes one {@link #scan} processes (the C++ {@code BYTES_PROCESSED}). */
    private static final int NUM_CHUNKS = Math.max(1, (32 + Simd8.SIZE - 1) / Simd8.SIZE);
    private static final int BYTES_PROCESSED = NUM_CHUNKS * Simd8.SIZE;

    private BackslashAndQuote() {
        // no instantiation; pure static utility
    }

    /**
     * How many source bytes one {@link #scan} processes (the C++ {@code BYTES_PROCESSED}).
     *
     * @return the number of bytes one scan copies and inspects
     */
    public static int bytesProcessed() {
        return BYTES_PROCESSED;
    }

    /**
     * Copy {@code bytesProcessed()} bytes from {@code src} to {@code dst} and locate the first
     * backslash and first quote among them.
     *
     * @param src source segment (readable for {@code bytesProcessed()} bytes, plus padding)
     * @param srcPos source byte offset
     * @param dst destination segment (writable for {@code bytesProcessed()} bytes)
     * @param dstPos destination byte offset
     * @return the action ({@link #ACTION_NONE}, {@link #ACTION_BACKSLASH} or
     *         {@link #ACTION_QUOTE_FIRST}) in the low 2 bits, ORed with the position of the
     *         relevant character shifted up by 2. The index is the quote position for
     *         {@link #ACTION_QUOTE_FIRST} and the backslash position for {@link #ACTION_BACKSLASH};
     *         it is meaningless for {@link #ACTION_NONE}.
     */
    public static long scan(MemorySegment src, long srcPos, MemorySegment dst, long dstPos) {
        // Port of the C++ backslash_and_quote::copy_and_find: copy the chunk(s) covering
        // BYTES_PROCESSED bytes to dst and pack their backslash/quote bitmasks into a bitmask
        // where bit i (0..bytesProcessed-1) is the position in the block.
        long bsBits;
        long quoteBits;
        if (Simd8.SIZE == 16) {
            // Specialized 16-byte-lane path (arm64/NEON, the "two 16-byte simd8" kernel):
            // exactly two chunks, packed with hardcoded shifts. Avoids the general loop's
            // per-chunk variable-shift + OR. Simd8.SIZE is a final, so the JIT folds this
            // branch away on a 16-byte host.
            ByteVector c0 = Simd8.load(src, srcPos);
            ByteVector c1 = Simd8.load(src, srcPos + 16);
            Simd8.store(c0, dst, dstPos);
            Simd8.store(c1, dst, dstPos + 16);
            // Each 16-lane toBitmask() is 16 bits; keep the low-half mask for parity with the
            // C++ packing, and shift the second half up into bits 16..31. eqToBitmask avoids
            // the eq()->bytes->mask round-trip (several x faster on the hot path).
            bsBits = (Simd8.eqToBitmask(c0, Simd8.SPLAT_BACKSLASH) & 0xFFFF)
                   | (Simd8.eqToBitmask(c1, Simd8.SPLAT_BACKSLASH) << 16);
            quoteBits = (Simd8.eqToBitmask(c0, Simd8.SPLAT_QUOTE) & 0xFFFF)
                      | (Simd8.eqToBitmask(c1, Simd8.SPLAT_QUOTE) << 16);
        } else {
            // General path for wider (haswell 32, icelake 64) or narrower lanes: one chunk per
            // Simd8.SIZE, packing each bitmask at its lane offset.
            long b = 0;
            long q = 0;
            for (int i = 0; i < NUM_CHUNKS; i++) {
                ByteVector chunk = Simd8.load(src, srcPos + (long) i * Simd8.SIZE);
                Simd8.store(chunk, dst, dstPos + (long) i * Simd8.SIZE);
                b |= Simd8.eqToBitmask(chunk, Simd8.SPLAT_BACKSLASH) << ((long) i * Simd8.SIZE);
                q |= Simd8.eqToBitmask(chunk, Simd8.SPLAT_QUOTE) << ((long) i * Simd8.SIZE);
            }
            bsBits = b;
            quoteBits = q;
        }
        int action;
        int index;
        // has_quote_first: a quote strictly before the first backslash — identical on every
        // architecture: ((bs_bits - 1) & quote_bits) != 0.
        if (((bsBits - 1) & quoteBits) != 0) {
            action = ACTION_QUOTE_FIRST;
            index = Long.numberOfTrailingZeros(quoteBits);
        } else if (bsBits != 0) {
            // A backslash with no earlier quote. C++ reads has_backslash as bs_bits != 0
            // (arm64/westmere) or ((quote_bits - 1) & bs_bits) != 0 (icelake); the icelake
            // form exists only because it is consulted when has_quote_first is false, where
            // the two are equivalent (a backslash not preceded by a quote is always below the
            // first quote). So bs_bits != 0 suffices for every width here.
            action = ACTION_BACKSLASH;
            index = Long.numberOfTrailingZeros(bsBits);
        } else {
            action = ACTION_NONE;
            index = 0;
        }
        return action | ((long) index << 2);
    }
}