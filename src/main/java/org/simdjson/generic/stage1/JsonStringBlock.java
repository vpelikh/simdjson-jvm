package org.simdjson.generic.stage1;

/**
 * The string-scan result for one 64-byte block: masks of escaped characters, real quotes and
 * in-string characters (used by the SIMD scanner).
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::json_string_block}
 * ({@code src/generic/stage1/json_string_scanner.h}). All masks are 64-bit, one bit per byte
 * of the block.
 *
 * @param escaped  mask of escaped characters
 * @param quote    mask of real quotes
 * @param inString mask of in-string characters (includes start quote, excludes end quote)
 */
public record JsonStringBlock(long escaped, long quote, long inString) {

    /** Only characters inside the string (not including the quotes). */
    public long stringContent() {
        return inString & ~quote;
    }

    /** Whether the given characters are inside a string (only works on non-quotes). */
    public long nonQuoteInsideString(long mask) {
        return mask & inString;
    }

    /** Whether the given characters are outside a string (only works on non-quotes). */
    public long nonQuoteOutsideString(long mask) {
        return mask & ~inString;
    }

    /** Tail of string (everything except the start quote). */
    public long stringTail() {
        return inString ^ quote;
    }
}