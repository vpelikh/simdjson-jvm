package org.simdjson.generic.stage2;

import org.simdjson.vector.Simd8;

import jdk.incubator.vector.ByteVector;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * The SIMD {@code backslash_and_quote} string scanner: finds the first character the escape scanner
 * stops on (a quote or a backslash) within a chunk of the string body, copying the bytes it examined
 * into the destination. Port of the C++ per-architecture {@code backslash_and_quote} in
 * {@code *stringparsing_defs.h}.
 *
 * <p>The scanner adapts to the host SIMD lane width ({@link Simd8#SIZE}) and reproduces each
 * architecture's {@code BYTES_PROCESSED} window (arm64/westmere/haswell = 32, icelake = 64), which is
 * also what {@link #bytesProcessed()} reports and what {@link StringParsing} advances by when the scan
 * comes back {@link #ACTION_NONE}. It implements the {@link #scan} contract used by
 * {@link StringParsing#parseString}.
 *
 * <p>Two refinements over the literal C++ port this replaced: the quote test and the backslash test
 * are merged into one vector mask so a chunk costs a single mask extraction instead of two, and the
 * scan returns at the first window chunk holding a stop character instead of examining the whole
 * window. Both cut work without changing results: the caller only ever consumes "the first stop
 * character and whether it was a quote or a backslash", and bytes past that character are never read
 * out of the destination (the unescaped length is derived from the returned index alone). On a corpus
 * of short object keys — where the terminating quote sits inside the first 16 bytes — the second
 * point means one masked load/store/compare instead of two of each.
 *
 * <p>Measured deltas, the async-profiler attribution and the corpora where this did <em>not</em> move
 * the needle: {@code docs/perf/0008-string-scanner-stop-character-test.md}. Why the analogous
 * "remove the bounds checks" idea in stage 1 paid nothing is
 * {@code docs/perf/0009-removing-checks-not-touches-does-not-pay.md}.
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
     * Copy the scanned part of a {@code bytesProcessed()}-sized chunk from {@code src} to
     * {@code dst} and locate the first character the escape scanner stops on — whichever of
     * {@code '"'} or {@code '\'} comes first.
     *
     * <p>Chunks are examined oldest-first and the scan returns at the first chunk holding such a
     * character, so a string that terminates inside the first chunk never pays for the rest of the
     * window: those bytes are neither read nor written to {@code dst}. Everything below the reported
     * index is always copied, and a {@link #ACTION_NONE} result means the whole window was.
     *
     * <p>The membership test merges both characters into one vector mask and extracts it once.
     * AArch64 has no mask-to-GPR {@code movemask}, so each {@code VectorMask.toLong()} spills the
     * predicate through memory; testing for the quote and the backslash separately doubled that cost
     * for information the caller only consumes as "the first stop character, whatever it is".
     * Deciding <em>which</em> character it is costs one scalar byte load, only on the iteration that
     * actually finds one.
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
        // Port of the C++ backslash_and_quote::copy_and_find, narrowed to one stop-character test.
        // NUM_CHUNKS and Simd8.SIZE are finals, so this loop folds to straight-line code per width:
        // two chunk tests on the 16-byte-lane hosts (arm64 NEON / SSE = the C++ "two simd8" kernel).
        for (int i = 0; i < NUM_CHUNKS; i++) {
            final long off = (long) i * Simd8.SIZE;
            ByteVector chunk = Simd8.load(src, srcPos + off);
            Simd8.store(chunk, dst, dstPos + off);
            long stopBits = Simd8.eqAnyToBitmask(chunk, Simd8.SPLAT_QUOTE, Simd8.SPLAT_BACKSLASH);
            if (stopBits != 0) {
                // The lowest set bit is the first stop character of the window, so this reproduces
                // the C++ branch structure exactly: a quote below the first backslash is
                // has_quote_first, anything else reached first is has_backslash. Which of the two it
                // was needs one byte, read only here.
                final int index = (int) (Long.numberOfTrailingZeros(stopBits) + off);
                final int ch = src.get(ValueLayout.JAVA_BYTE, srcPos + index) & 0xff;
                return (ch == '"' ? ACTION_QUOTE_FIRST : ACTION_BACKSLASH) | ((long) index << 2);
            }
        }
        return ACTION_NONE;
    }
}