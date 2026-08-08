package org.simdjson.internal;

/**
 * Integer conversion and Java-canonical binary64 formatting. Digit generation is
 * the binary64 Dragonbox port from {@code c++/src/to_chars.cpp}, not a call to the
 * JDK's floating-point formatter. Java's choice among one- and two-digit decimals
 * is resolved by the exact-arithmetic fallback.
 */
public final class ToChars {
    private static final String DIGITS =
            "0001020304050607080910111213141516171819"
            + "2021222324252627282930313233343536373839"
            + "4041424344454647484950515253545556575859"
            + "6061626364656667686970717273747576777879"
            + "8081828384858687888990919293949596979899";

    private ToChars() {}

    public static String toChars(long value) {
        char[] buffer = new char[20];
        return new String(buffer, 0, writeLong(buffer, value));
    }

    public static String toChars(int value) { return toChars((long) value); }

    public static void appendLong(StringBuilder destination, long value) {
        char[] buffer = new char[20];
        destination.append(buffer, 0, writeLong(buffer, value));
    }

    /** Writes at offset zero. The caller must provide space for the result. */
    public static int writeLong(char[] buffer, long value) {
        // Work in the negative domain so MIN_VALUE never needs to be negated.
        boolean negative = value < 0;
        long n = negative ? value : -value;
        int digits = 1;
        for (long q = n; q <= -10; q /= 10) digits++;
        int length = digits + (negative ? 1 : 0);
        int p = length;
        while (n <= -100) {
            long q = n / 100;
            int index = (int) (q * 100 - n) * 2;
            buffer[--p] = DIGITS.charAt(index + 1);
            buffer[--p] = DIGITS.charAt(index);
            n = q;
        }
        if (n <= -10) {
            int index = (int) -n * 2;
            buffer[--p] = DIGITS.charAt(index + 1);
            buffer[--p] = DIGITS.charAt(index);
        } else {
            buffer[--p] = (char) ('0' - n);
        }
        if (negative) buffer[0] = '-';
        return length;
    }

    /** Matches the canonical Java 19+ decimal selection and notation rules. */
    public static String toChars(double value) {
        if (Double.isNaN(value)) return "NaN";
        if (value == Double.POSITIVE_INFINITY) return "Infinity";
        if (value == Double.NEGATIVE_INFINITY) return "-Infinity";
        if (value == 0) return Double.doubleToRawLongBits(value) < 0 ? "-0.0" : "0.0";
        if (fastPath(value)) return fastPathRender(value);
        return grisuExponentRender(value);
    }

    /** Exact small integers that can be rendered without decimal digit generation. */
    public static boolean fastPath(double value) {
        return Double.isFinite(value) && Math.abs(value) < 1e7 && value == (long) value;
    }

    public static String fastPathRender(double value) {
        if (!fastPath(value) || value == 0) {
            if (value == 0) return Double.doubleToRawLongBits(value) < 0 ? "-0.0" : "0.0";
            return grisuExponentRender(value);
        }
        return toChars((long) value) + ".0";
    }

    /** Whether a positive magnitude has a normal binary exponent. */
    public static boolean grisuExponent(double magnitude) {
        return Double.isFinite(magnitude) && magnitude >= Double.MIN_NORMAL;
    }

    /**
     * Grisu's fixed-point decimal exponent estimate, floor(log10(2^e)).
     * Valid for binary64 exponents [-1074, 1023]. Dragonbox uses the same
     * exponent scaling principle when selecting its cached power.
     */
    public static int grisuExponent(int binaryExponent) {
        if (binaryExponent < -1074 || binaryExponent > 1023) {
            throw new IllegalArgumentException("Not a binary64 exponent: " + binaryExponent);
        }
        return Dragonbox.floorLog10Pow2(binaryExponent);
    }

    /** Cached-power Dragonbox digit generation, followed by Java notation. */
    public static String grisuExponentRender(double value) {
        if (!Double.isFinite(value) || value == 0) return toChars(value);
        Dragonbox.Decimal decimal = Dragonbox.toDecimal(Math.abs(value));
        // Java considers both one- and two-digit candidates when the shortest
        // decimal has one digit (notably MIN_VALUE: 4.9E-324, not 5.0E-324).
        if (decimal.significand() < 10) return fallback(value);
        return format(decimal, value < 0);
    }

    /** Independent exact-arithmetic shortest-decimal conversion, including subnormals. */
    public static String fallback(double value) {
        if (!Double.isFinite(value) || value == 0) return toChars(value);
        return format(ExactDoubleDecimal.toDecimal(Math.abs(value)), value < 0);
    }

    static String format(Dragonbox.Decimal decimal, boolean negative) {
        long significand = decimal.significand();
        int exponent = decimal.exponent();
        while (significand % 10 == 0) {
            significand /= 10;
            exponent++;
        }
        char[] digits = new char[20];
        int count = writeLong(digits, significand);
        int point = count + exponent;
        StringBuilder result = new StringBuilder(25);
        if (negative) result.append('-');
        if (point > 0 && point <= 7) {
            if (point >= count) {
                result.append(digits, 0, count);
                for (int i = count; i < point; i++) result.append('0');
                result.append(".0");
            } else {
                result.append(digits, 0, point).append('.').append(digits, point, count - point);
            }
        } else if (point <= 0 && point > -3) {
            result.append("0.");
            for (int i = point; i < 0; i++) result.append('0');
            result.append(digits, 0, count);
        } else {
            result.append(digits[0]).append('.');
            if (count == 1) result.append('0');
            else result.append(digits, 1, count - 1);
            result.append('E');
            appendLong(result, point - 1);
        }
        return result.toString();
    }
}
