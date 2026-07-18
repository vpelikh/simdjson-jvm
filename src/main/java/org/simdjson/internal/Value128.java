package org.simdjson.internal;

/**
 * A 128-bit unsigned integer, the product of two 64-bit words.
 *
 * <p>1:1 port of the C++ {@code simdjson::internal::value128} struct:
 * <blockquote><pre>
 * struct value128 { uint64_t low; uint64_t high; };
 * </pre></blockquote>
 *
 * <p>Unlike the C++ aggregate (which lives on the stack), this port does <em>not</em>
 * materialize a value object. Both halves are plain {@code long} bit patterns that the
 * caller keeps in local variables, so no object is ever allocated. This class is a pure
 * static utility mirroring C++'s {@code full_multiplication}:
 * <blockquote><pre>
 * internal::value128 full_multiplication(uint64_t value1, uint64_t value2) {
 *   value128 answer;
 *   answer.low  = uint64_t(value1 * value2);
 *   answer.high = uint64_t((value1 * value2) >> 64);
 *   return answer;
 * }
 * </pre></blockquote>
 */
public final class Value128 {

    private Value128() {
        // static utility
    }

    /**
     * The low 64 bits of {@code value1 * value2} ({@code full_multiplication().low}).
     *
     * <p>{@code long} multiplication wraps mod 2^64, exactly matching C++ {@code uint64_t}.
     *
     * @param value1 the first 64-bit word
     * @param value2 the second 64-bit word
     * @return the low 64 bits of the product
     */
    public static long low(long value1, long value2) {
        return value1 * value2;
    }

    /**
     * The high 64 bits of {@code value1 * value2} ({@code full_multiplication().high}).
     *
     * @param value1 the first 64-bit word
     * @param value2 the second 64-bit word
     * @return the high 64 bits of the product (the unsigned carry)
     */
    public static long high(long value1, long value2) {
        return Math.unsignedMultiplyHigh(value1, value2);
    }
}