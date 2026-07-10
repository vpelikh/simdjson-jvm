package org.simdjson.generic.stage1;

/**
 * A block of scanned JSON, with information on operators and scalars.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::json_block}
 * ({@code src/generic/stage1/json_scanner.h}).
 *
 * <p>It fuses the string and character scans, masking out tokens that are part of a string.
 * A <em>structural start</em> is a pseudo-structural character: a structural character
 * ({@code [ ] &#123; &#125; : ,}) or the start of a scalar run ({@code 123}, {@code true},
 * {@code "abc"}).
 */
public record JsonBlock(JsonStringBlock string, JsonCharacterBlock characters,
                        long followsPotentialNonquoteScalar) {

    /** The start of structurals (pseudo-structural characters, excluding those inside strings). */
    public long structuralStart() {
        return potentialStructuralStart() & ~string.stringTail();
    }

    /** All JSON whitespace (i.e. not in a string). */
    public long whitespace() {
        return nonQuoteOutsideString(characters.whitespace());
    }

    /** Whether the given characters are inside a string (only works on non-quotes). */
    public long nonQuoteInsideString(long mask) {
        return string.nonQuoteInsideString(mask);
    }

    /** Whether the given characters are outside a string (only works on non-quotes). */
    public long nonQuoteOutsideString(long mask) {
        return string.nonQuoteOutsideString(mask);
    }

    /**
     * Potential structurals (i.e. disregarding strings): structural elements plus scalar starts.
     */
    private long potentialStructuralStart() {
        return characters.op() | potentialScalarStart();
    }

    /**
     * The start of non-operator runs, like {@code 123}, {@code true} and {@code "abc"}.
     * It may reside inside a string.
     */
    private long potentialScalarStart() {
        // The term "scalar" refers to anything except structural characters and white space
        // (so letters, numbers, quotes). Whenever it is preceded by something that is not a
        // structural element ({,},[,],:, ") nor white-space, we know it is structurally irrelevant.
        return characters.scalar() & ~followsPotentialScalar();
    }

    /** Whether the given character is immediately after a non-operator like 123, true. */
    private long followsPotentialScalar() {
        // _follows_potential_nonquote_scalar marks any character that follows a character that
        // is not a structural element nor a quote nor white space. Within quoted regions
        // anything could be marked (irrelevant).
        return followsPotentialNonquoteScalar;
    }
}