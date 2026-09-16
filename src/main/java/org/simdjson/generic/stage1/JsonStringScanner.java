package org.simdjson.generic.stage1;

import org.simdjson.vector.Simd8;
import org.simdjson.vector.Simd8x64;

/**
 * Scans blocks for string characters, storing the state necessary to do so.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::json_string_scanner}
 * ({@code src/generic/stage1/json_string_scanner.h}). Operates on 64-byte SIMD blocks via
 * {@link #next(Simd8x64)}, driven by per-byte equality masks.
 */
public final class JsonStringScanner {

    /** Scans for escape characters. */
    private final JsonEscapeScanner escapeScanner = new JsonEscapeScanner();

    /**
     * Whether the last iteration was still inside a string (all 1's = true, all 0's = false).
     * A full 64-bit mask (all bits set) when inside a string.
     */
    private long prevInString = 0L;

    /**
     * Return a mask of all string characters plus end quotes, given a 64-byte block.
     *
     * <p>{@code prev_escaped} is overflow saying whether the next character is escaped;
     * {@code prev_in_string} is overflow saying whether we're still in a string. Backslash
     * sequences outside of quotes are detected in stage 2.
     *
     * @param in the 64-byte block
     * @return the string block
     */
    public JsonStringBlock next(Simd8x64 in) {
        final long backslash = in.eq(Simd8.SPLAT_BACKSLASH);
        final JsonEscapeScanner.EscapedAndEscape ea = escapeScanner.next(backslash);
        final long escaped = ea.escaped();
        final long quote = in.eq(Simd8.SPLAT_QUOTE) & ~escaped;

        //
        // prefix_xor flips on bits inside the string (and flips off the end quote).
        // Then we xor with prev_in_string: if we were in a string already, its effect is
        // flipped (characters inside strings are outside, and characters outside are inside).
        //
        final long inString = BitManipulation.prefixXor(quote) ^ prevInString;

        //
        // Check if we're still in a string at the end of the box so the next block knows.
        //
        prevInString = inString >> 63;

        // Use ^ to turn the beginning quote off, and the end quote on.
        return new JsonStringBlock(escaped, quote, inString);
    }

    /** The escaped-character mask for the given backslash mask (delegates to the escape scanner). */
    public long escaped(long backslash) {
        return escapeScanner.nextEscaped(backslash);
    }

    /**
     * Scalar tail for callers that computed {@code quote} inline: apply the in-string prefix
     * state and carry it to the next block.
     *
     * @param quote the real-quote mask
     * @return the in-string mask
     */
    long finish(long quote) {
        final long inString = BitManipulation.prefixXor(quote) ^ prevInString;
        prevInString = inString >> 63;
        return inString;
    }

    /**
     * Whether a string is unclosed at the end of the scanned blocks.
     *
     * @return {@code true} if a string is unclosed
     */
    public boolean finishUnclosed() {
        return prevInString != 0;
    }
}