package org.simdjson.ondemand;

/**
 * The automatically determined type of a JSON number.
 *
 * <p>1:1 port of the C++ {@code simdjson::number_type} enum ({@code generic/base.h}).
 */
public enum NumberType {
    /** A binary64 number. */
    FLOATING_POINT_NUMBER(1),
    /** A signed integer that fits in a 64-bit word using two's complement. */
    SIGNED_INTEGER(2),
    /** A positive integer larger or equal to {@code 1 << 63}. */
    UNSIGNED_INTEGER(3),
    /** A big integer that does not fit in a 64-bit word. */
    BIG_INTEGER(4);

    private final int value;

    NumberType(int value) {
        this.value = value;
    }

    /** The C++ numeric value of this type. */
    public int value() {
        return value;
    }

    @Override
    public String toString() {
        return switch (this) {
            case FLOATING_POINT_NUMBER -> "floating-point number (binary64)";
            case SIGNED_INTEGER -> "integer in [-9223372036854775808,9223372036854775808)";
            case UNSIGNED_INTEGER -> "unsigned integer in [9223372036854775808,18446744073709551616)";
            case BIG_INTEGER -> "big integer";
        };
    }
}
