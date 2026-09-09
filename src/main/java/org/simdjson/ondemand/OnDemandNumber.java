package org.simdjson.ondemand;

import org.simdjson.generic.NumberTarget;

/**
 * A dynamically-typed JSON number.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::number} struct
 * ({@code generic/ondemand/json_type.h}). An {@code OnDemandNumber} may contain an integer
 * or floating-point value; simdjson autodetects the type. You must check the type before
 * accessing the value: it is an error to call {@link #getInt64()} when
 * {@link #getNumberType()} is not {@link NumberType#SIGNED_INTEGER} (i.e. when
 * {@link #isInt64()} is false).
 *
 * <p>Because Java cannot represent an unsigned {@code long} as a distinct type, an unsigned
 * 64-bit value is stored as the raw 64-bit {@code long} bit pattern (matching the C++
 * {@code uint64_t}). {@link #getUint64()} returns that raw pattern.
 *
 * <p>Implements {@link NumberTarget} so it can be filled in a single pass by
 * {@code numberparsing::parse_number} (like the C++ {@code number} struct).
 */
public final class OnDemandNumber implements NumberTarget {

    private double floatingPoint;
    private long signedValue;
    private long unsignedValue;

    private NumberType type;

    /**
     * Create an invalid number (defaults to {@link NumberType#SIGNED_INTEGER}).
     */
    public OnDemandNumber() {
        this.type = NumberType.SIGNED_INTEGER;
    }

    /**
     * The automatically determined type of this number.
     *
     * @return {@link NumberType#FLOATING_POINT_NUMBER}, {@link NumberType#SIGNED_INTEGER},
     *         {@link NumberType#UNSIGNED_INTEGER} or {@link NumberType#BIG_INTEGER}
     */
    public NumberType getNumberType() {
        return type;
    }

    /**
     * Whether this number is an unsigned integer ({@code >= 1 << 63}).
     */
    public boolean isUint64() {
        return type == NumberType.UNSIGNED_INTEGER;
    }

    /**
     * This number as an unsigned 64-bit value, returned as the raw {@code long} bit pattern.
     * Only valid when {@link #isUint64()} is {@code true}.
     *
     * @return the raw 64 bits of the unsigned value
     */
    public long getUint64() {
        return unsignedValue;
    }

    /**
     * Whether this number is a signed integer.
     */
    public boolean isInt64() {
        return type == NumberType.SIGNED_INTEGER;
    }

    /**
     * This number as a signed 64-bit integer. Only valid when {@link #isInt64()} is {@code true}.
     */
    public long getInt64() {
        return signedValue;
    }

    /**
     * Whether this number is a floating-point (binary64) number.
     */
    public boolean isDouble() {
        return type == NumberType.FLOATING_POINT_NUMBER;
    }

    /**
     * This number as a double. Only valid when {@link #isDouble()} is {@code true}.
     */
    public double getDouble() {
        return floatingPoint;
    }

    /**
     * Convert this number to a double. Though it always succeeds, the conversion may be lossy
     * if the number cannot be represented exactly.
     */
    public double asDouble() {
        return switch (type) {
            case FLOATING_POINT_NUMBER -> floatingPoint;
            case SIGNED_INTEGER -> (double) signedValue;
            case UNSIGNED_INTEGER -> asUnsignedDouble(unsignedValue);
            case BIG_INTEGER -> throw new IllegalStateException("Cannot convert a big integer to a double");
        };
    }

    @Override
    public String toString() {
        return switch (type) {
            case FLOATING_POINT_NUMBER -> Double.toString(floatingPoint);
            case SIGNED_INTEGER -> Long.toString(signedValue);
            case UNSIGNED_INTEGER -> Long.toUnsignedString(unsignedValue);
            case BIG_INTEGER -> "big integer";
        };
    }

    /**
     * Interpret a {@code long} as an unsigned 64-bit value and widen it to double, correctly
     * rounded to nearest-even, matching C++ {@code double(uint64_t)}.
     *
     * <p>For an unsigned value {@code u >= 2^63} every representable double is a multiple of
     * {@code 2^11}; rounding {@code u >> 11} by the dropped remainder (round-half-to-even) and
     * scaling by {@code 2^11} is exact. See {@code DomElement.asUnsignedDouble} for the same
     * construction and the two bugs the naive form had ({@code 1L << 63} is negative, and it
     * drops the round-up carry).
     */
    private static double asUnsignedDouble(long value) {
        if (value >= 0) {
            return (double) value;
        }
        long q = value >>> 11;
        long r = value & 0x7FFL;
        if (r > 1024L || (r == 1024L && (q & 1L) == 1L)) {
            q++;
        }
        return (double) q * 2048.0;
    }

    // ------------------------------------------------------------------
    // Write access (implemented as a single-pass NumberParsing target)
    // ------------------------------------------------------------------

    @Override
    public void appendS64(long value) {
        this.signedValue = value;
        this.type = NumberType.SIGNED_INTEGER;
    }

    @Override
    public void appendU64(long value) {
        this.unsignedValue = value;
        this.type = NumberType.UNSIGNED_INTEGER;
    }

    @Override
    public void appendDouble(double value) {
        this.floatingPoint = value;
        this.type = NumberType.FLOATING_POINT_NUMBER;
    }
}