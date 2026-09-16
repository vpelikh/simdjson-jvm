package org.simdjson.generic.stage1;

import org.simdjson.vector.Simd8x64;

/**
 * Scans JSON for important bits: structural characters or 'operators', strings, and scalars.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::json_scanner}
 * ({@code src/generic/stage1/json_scanner.h}). This class is the SIMD scanner that produces a
 * {@link JsonBlock} per 64-byte block.
 */
public final class JsonScanner {

    /** Whether the last character of the previous iteration is part of a scalar token. */
    private long prevScalar = 0L;

    private final JsonStringScanner stringScanner = new JsonStringScanner();

    /**
     * Scan the next 64-byte block.
     *
     * @param in the block
     * @return the fused JSON block
     */
    public JsonBlock next(Simd8x64 in) {
        JsonStringBlock strings = stringScanner.next(in);
        // identifies the white-space and the structural characters
        JsonCharacterBlock characters = JsonCharacterBlock.classify(in);
        // The term "scalar" refers to anything except structural characters and white space
        // (so letters, numbers, quotes). We want follows_scalar to mark anything that follows
        // a non-quote scalar (so letters and numbers).
        //
        // A terminal quote should either be followed by a structural character or nothing.
        // However, we still want ' "a string"true ' to mark the 't' of 'true' as a potential
        // pseudo-structural character just like we would if we had ' "a string" true '; otherwise
        // we may need to add an extra check when parsing strings.
        long nonquoteScalar = characters.scalar() & ~strings.quote();
        // follows carries the previous overflow bit and updates prevScalar (by reference in
        // C++) to the current overflow (the block's top bit).
        long result = nonquoteScalar << 1 | prevScalar;
        prevScalar = nonquoteScalar >>> 63;
        long followsNonquoteScalar = result;
        return new JsonBlock(strings, characters, followsNonquoteScalar);
    }

    /** The escaped-character mask for a backslash mask (delegates to the string scan state). */
    public long escaped(long backslash) {
        return stringScanner.escaped(backslash);
    }

    /** Apply the in-string prefix state for a quote mask computed inline. */
    public long finishInString(long quote) {
        return stringScanner.finish(quote);
    }

    /**
     * Whether a string is unclosed at the end of the scanned blocks.
     *
     * @return {@code true} if a string is unclosed
     */
    public boolean finishUnclosed() {
        return stringScanner.finishUnclosed();
    }
}