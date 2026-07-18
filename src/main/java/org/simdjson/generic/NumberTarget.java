package org.simdjson.generic;

/**
 * A target for the single-pass number parser.
 *
 * <p>1:1 port of the C++ {@code W& writer} template parameter of
 * {@code numberparsing::parse_number} / {@code write_float}: a type that receives the parsed
 * signed 64-bit, unsigned 64-bit, or double value. Both the DOM tape writer
 * ({@link org.simdjson.generic.stage2.TapeWriter}) and the on-demand {@code number} struct
 * implement this interface, allowing {@link NumberParsing#parseNumber} to fill either target
 * in a single pass.
 */
public interface NumberTarget {

    /** Store a signed 64-bit value. */
    void appendS64(long value);

    /** Store an unsigned 64-bit value (raw bits). */
    void appendU64(long value);

    /** Store a double value. */
    void appendDouble(double value);
}