package org.simdjson.generic.stage1;


/**
 * Scans for escape characters in JSON, taking care with multiple backslashes
 * ({@code \\n} vs. {@code \n}).
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::json_escape_scanner}
 * ({@code src/generic/stage1/json_escape_scanner.h}). It is a stateless-within-a-block
 * accumulator: given the mask of backslash characters of a block, it returns the masks of
 * escaped characters (those following an unescaped backslash) and of the escape characters
 * themselves, carrying a single bit of state ({@code nextIsEscaped}) across block boundaries.
 */
public final class JsonEscapeScanner {

    /** Mask of the actual escape characters (the backslashes themselves). */
    private long nextIsEscaped = 0L;

    private static final long ODD_BITS = 0xAAAAAAAAAAAAAAAAL;

    /** The masks produced by {@link #next(long)}. */
    public record EscapedAndEscape(
            /**
             * Mask of escaped characters:
             * <pre>
             * \n \\n \\\n \\\\n \
             * 0100100010100101000
             *  n  \   \ n  \ \
             * </pre>
             */
            long escaped,
            /**
             * Mask of escape characters:
             * <pre>
             * \n \\n \\\n \\\\n \
             * 1001000101001010001
             * \  \   \ \  \ \   \
             * </pre>
             */
            long escape) {
    }

    /**
     * Get a mask of both escape and escaped characters (the characters following a backslash).
     *
     * @param backslash a mask of the characters that can escape others (but could be escaped
     *        themselves), e.g. {@code block == '\\'}
     * @return the escaped-and-escape masks
     */
    public EscapedAndEscape next(long backslash) {
        if (backslash == 0) {
            return new EscapedAndEscape(nextEscapedWithoutBackslashes(), 0);
        }
        long escapeAndTerminalCode = nextEscapeAndTerminalCode(backslash & ~this.nextIsEscaped);
        long escaped = escapeAndTerminalCode ^ (backslash | this.nextIsEscaped);
        long escape = escapeAndTerminalCode & backslash;
        this.nextIsEscaped = escape >>> 63;
        return new EscapedAndEscape(escaped, escape);
    }

    /**
     * The escaped-character mask for this block, without materializing the {@link EscapedAndEscape}
     * record. Small and scalar so it stays inlined at call sites that hold their SIMD chunks as
     * locals.
     *
     * @param backslash mask of the characters that can escape others
     * @return the mask of escaped characters
     */
    public long nextEscaped(long backslash) {
        if (backslash == 0) {
            long escaped = this.nextIsEscaped;
            this.nextIsEscaped = 0;
            return escaped;
        }
        long escapeAndTerminalCode = nextEscapeAndTerminalCode(backslash & ~this.nextIsEscaped);
        long escaped = escapeAndTerminalCode ^ (backslash | this.nextIsEscaped);
        long escape = escapeAndTerminalCode & backslash;
        this.nextIsEscaped = escape >>> 63;
        return escaped;
    }

    /** The escaped mask for an all-zero backslash block (kept for the inline fast path). */
    public long nextEscapedWithoutBackslashes() {
        long escaped = this.nextIsEscaped;
        this.nextIsEscaped = 0;
        return escaped;
    }

    /**
     * Returns a mask of the next escape characters (masking out escaped backslashes), along with
     * any non-backslash escape codes.
     *
     * <p>{@code \n \\n \\\n \\\\n} returns {@code 11 100 1011 10100}. The caller is expected to
     * mask out the first bit itself if the previous block had a trailing escape. AND the result
     * with {@code potentialEscape} to get just the escape characters; XOR the result with
     * {@code (potentialEscape | firstIsEscaped)} to get escaped characters.
     *
     * @param potentialEscape mask of unescaped backslash positions (bit 0 cleared if the previous
     *        block ended escalated)
     * @return the next escape-and-terminal-code mask
     */
    private static long nextEscapeAndTerminalCode(long potentialEscape) {
        // Escaped characters are characters following an escape.
        long maybeEscaped = potentialEscape << 1;

        // Turn on any *starting* escapes on an odd byte (actually all odd bits, for speed).
        long maybeEscapedAndOddBits = maybeEscaped | ODD_BITS;
        long evenSeriesCodesAndOddBits = maybeEscapedAndOddBits - potentialEscape;

        // Flip all odd bytes back with xor.
        return evenSeriesCodesAndOddBits ^ ODD_BITS;
    }
}