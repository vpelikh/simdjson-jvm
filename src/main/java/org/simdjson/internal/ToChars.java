package org.simdjson.internal;

import java.util.Arrays;

/**
 * Integer conversion and Java-canonical binary64 formatting. Digit generation is
 * the binary64 Zmij port from {@code c++/src/to_chars.cpp}, not a call to the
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
    /**
     * Layout regions inside a render buffer. The text itself is at most {@code MAX_TEXT}
     * characters -- a sign, seventeen significant digits, a point, an 'E', a sign and a
     * three-digit exponent -- and the two scratch runs sit past it so that composing never reads
     * bytes it has already overwritten: digits go into {@code DIGITS_AT}, the exponent's own
     * digits into {@code EXPONENT_AT}. Mirrors the fixed output window the C++ formatter hands to
     * {@code to_chars}, sized from the same worst-case spelling.
     */
    private static final int MAX_TEXT = 24;
    private static final int DIGITS_AT = MAX_TEXT + 1;               // 25..41: 17 significant digits
    private static final int EXPONENT_AT = DIGITS_AT + 17;           // 42..45: up to "-324"

    /** Length required of a buffer handed to {@link #appendTo(StringBuilder, double, Scratch)}. */
    public static final int BUFFER_LENGTH = EXPONENT_AT + 4;         // 49

    /** Notation kinds, decided in one place by {@link #notationOf}. */
    private static final int POINT_WITHIN_DIGITS = 0;   // dig.its
    private static final int POINT_PAST_DIGITS = 1;     // digits[000].0
    private static final int POINT_BELOW_FIRST = 2;     // 0.[000]digits
    private static final int POINT_SCIENTIFIC = 3;      // d[.igits]Ennn

    /**
     * A reusable layout buffer, so that serializing a document renders every number through storage
     * allocated once instead of per value. Instances hold no state between calls and are therefore
     * not safe for concurrent use -- own one per formatter or per thread, the way the C++ writer
     * keeps its output window on the stack. Obtain one from {@link #scratch()}.
     */
    public static final class Scratch {
        private final char[] buffer = new char[BUFFER_LENGTH];
        private final long[] significandAndExponent = new long[Zmij.BUFFER_SLOTS];

        private Scratch() {}
    }

    /** A fresh layout buffer for repeated rendering; see {@link Scratch}. */
    public static Scratch scratch() { return new Scratch(); }

    /** Matches the canonical Java 19+ decimal selection and notation rules. */
    public static String toChars(double value) {
        char[] work = new char[BUFFER_LENGTH];
        return new String(work, 0, render(value, work, new long[Zmij.BUFFER_SLOTS]));
    }

    /**
     * Appends the same text {@link #toChars(double)} returns straight into {@code destination}.
     * Nothing is rendered through an intermediate string, and passing a {@link Scratch} keeps the
     * layout itself allocation-free.
     */
    public static void appendTo(StringBuilder destination, double value) {
        appendTo(destination, value, scratch());
    }

    public static void appendTo(StringBuilder destination, double value, Scratch scratch) {
        destination.append(scratch.buffer, 0, render(value, scratch.buffer, scratch.significandAndExponent));
    }

    /**
     * Renders the canonical text of {@code value} at index zero of a layout buffer and returns its
     * length, folding through {@code pair}. Every entry point comes through here, so the non-finite
     * spellings, the integral short form and the notation branches have exactly one description of
     * what a value prints as. The buffer needs {@link #BUFFER_LENGTH} characters.
     */
    private static int render(double value, char[] b, long[] pair) {
        if (Double.isNaN(value)) {
            b[0] = 'N'; b[1] = 'a'; b[2] = 'N';
            return 3;
        }
        // As in toChars: negative zero carries a sign even though -0.0 < 0 compares false.
        boolean negative = Double.doubleToRawLongBits(value) < 0;
        if (value == 0) {
            int o = 0;
            if (negative) b[o++] = '-';
            b[o++] = '0'; b[o++] = '.'; b[o] = '0';
            return o + 1;
        }
        if (value == Double.POSITIVE_INFINITY) {
            System.arraycopy("Infinity".toCharArray(), 0, b, 0, 8);
            return 8;
        }
        if (value == Double.NEGATIVE_INFINITY) {
            b[0] = '-';
            System.arraycopy("Infinity".toCharArray(), 0, b, 1, 8);
            return 9;
        }
        double magnitude = Math.abs(value);
        int o = 0;
        if (negative) {
            b[o++] = '-';
        }
        if (fastPath(magnitude)) {                       // exact integer below ten million
            int count = writeDigitsAt(b, DIGITS_AT, (long) magnitude);
            System.arraycopy(b, DIGITS_AT, b, o, count);
            o += count;
            b[o++] = '.';
            b[o] = '0';
            return o + 1;                                // "<digits>.0"
        }
        shortestOf(magnitude, pair);
        return compose(b, o, pair[0], (int) pair[1]);
    }

    /**
     * The shortest round-trip decimal of a finite, positive, non-zero magnitude, stripped of
     * trailing zeros into {@code out} as significand and exponent. A candidate with a single
     * significant digit defers to the exact oracle, because that is where this port records Java's
     * habit of printing two digits there ({@code "4.9E-324"} where the closest decimal reads
     * {@code 5e-324}) -- a decision no candidate generator can reproduce. Both sizing and
     * rendering come through here, so they ask the same questions of the same digits.
     */
    private static void shortestOf(double magnitude, long[] out) {
        Zmij.generate(magnitude, out);
        if (out[0] < 10) {
            ExactDoubleDecimal.generate(magnitude, out);
        }
        while (out[0] >= 10 && out[0] % 10 == 0) {        // the shortest form has no trailing zero
            out[0] /= 10;
            out[1]++;
        }
    }

    /**
     * Lays the digits of {@code significand * 10^exponent} out into {@code b} starting at
     * {@code off}, reading its characters from the scratch region above the text so that one array
     * does both jobs, and returning the index just past the text.
     */
    private static int compose(char[] b, int off, long significand, int exponent) {
        int count = writeDigitsAt(b, DIGITS_AT, significand);
        int point = count + exponent;                    // digits before the decimal point
        int o = off;
        switch (notationOf(count, point)) {
            case POINT_PAST_DIGITS:
                System.arraycopy(b, DIGITS_AT, b, o, count);
                o += count;
                // This form only runs when point >= count, so the range cannot invert.
                Arrays.fill(b, o, o + point - count, '0');   // pad up to the decimal point
                o += point - count;
                b[o++] = '.';
                b[o] = '0';
                return o + 1;
            case POINT_WITHIN_DIGITS:
                System.arraycopy(b, DIGITS_AT, b, o, point);
                o += point;
                b[o++] = '.';
                System.arraycopy(b, DIGITS_AT + point, b, o, count - point);
                return o + count - point;
            case POINT_BELOW_FIRST:
                b[o++] = '0';
                b[o++] = '.';
                Arrays.fill(b, o, o - point, '0');       // zeros between the point and the digits
                o -= point;
                System.arraycopy(b, DIGITS_AT, b, o, count);
                return o + count;
            default:
                b[o++] = b[DIGITS_AT];
                b[o++] = '.';
                if (count == 1) {
                    b[o++] = '0';
                } else {
                    System.arraycopy(b, DIGITS_AT + 1, b, o, count - 1);
                    o += count - 1;
                }
                b[o++] = 'E';
                int scale = point - 1;                   // exponent of the first digit
                if (scale < 0) {
                    b[o++] = '-';
                }
                int width = writeDigitsAt(b, EXPONENT_AT, Math.abs((long) scale));
                System.arraycopy(b, EXPONENT_AT, b, o, width);
                return o + width;
        }
    }

    /**
     * Which notation a decimal with {@code count} significant digits and its point
     * {@code point} places from the first digit takes: fixed with the point inside the digits,
     * fixed padded out to the point with a {@code .0} tail, leading-zero fixed, or scientific with
     * a signed exponent. Sizing asks the same question through {@link #bodyWidth}, so the two
     * cannot answer it differently.
     */
    private static int notationOf(int count, int point) {
        if (point > 0 && point <= 7) {
            return point >= count ? POINT_PAST_DIGITS : POINT_WITHIN_DIGITS;
        }
        return point <= 0 && point > -3 ? POINT_BELOW_FIRST : POINT_SCIENTIFIC;
    }

    /**
     * Characters the notation writes around the digits themselves, sign excluded: the digits and
     * their point, or the mantissa and a signed exponent of at least two digits.
     */
    private static int bodyWidth(int notation, int count, int point) {
        switch (notation) {
            case POINT_PAST_DIGITS: return point + 2;             // digits, padding, ".0"
            case POINT_WITHIN_DIGITS: return count + 1;           // digits around the point
            case POINT_BELOW_FIRST: return 2 - point + count;     // "0." zeros digits
            default:
                int scale = point - 1;
                return 3 + Math.max(count - 1, 1)                // digit, point, mantissa, 'E'
                        + digitCount(Math.abs((long) scale)) + (scale < 0 ? 1 : 0);
        }
    }

    /** Writes the unsigned decimal digits of {@code value} at {@code off}; returns how many. */
    private static int writeDigitsAt(char[] dst, int off, long value) {
        int digits = 1;
        for (long limit = 10; value >= limit; limit *= 10) {
            digits++;
        }
        int p = off + digits;
        long v = value;
        while (v >= 100) {
            long q = v / 100;
            int index = (int) (v - q * 100) * 2;
            dst[--p] = DIGITS.charAt(index + 1);
            dst[--p] = DIGITS.charAt(index);
            v = q;
        }
        if (v >= 10) {
            dst[--p] = DIGITS.charAt((int) v * 2 + 1);
            dst[--p] = DIGITS.charAt((int) v * 2);
        } else {
            dst[--p] = (char) ('0' + v);
        }
        return digits;
    }

    /** Exact small integers that can be rendered without decimal digit generation. */
    public static boolean fastPath(double value) {
        return Double.isFinite(value) && Math.abs(value) < 1e7 && value == (long) value;
    }

    /** Whether a positive magnitude has a normal binary exponent. */
    public static boolean grisuExponent(double magnitude) {
        return Double.isFinite(magnitude) && magnitude >= Double.MIN_NORMAL;
    }

    /**
     * Grisu's fixed-point decimal exponent estimate, floor(log10(2^e)).
     * Valid for binary64 exponents [-1074, 1023]. Zmij uses the same exponent
     * scaling principle when selecting its cached power.
     */
    public static int grisuExponent(int binaryExponent) {
        if (binaryExponent < -1074 || binaryExponent > 1023) {
            throw new IllegalArgumentException("Not a binary64 exponent: " + binaryExponent);
        }
        return Zmij.computeDecExp(binaryExponent, true);
    }

    /**
     * The text of {@code value} folded straight through the exact oracle instead of through the
     * candidate generator -- the same second opinion {@link #shortestOf} takes when a candidate
     * leaves a single significant digit, applied to every magnitude. Kept independent on purpose:
     * the two routes agreeing across the whole range is evidence that neither borrows the JDK's
     * answer, and it is how the Zmij port is checked against exact arithmetic.
     */
    public static String fallback(double value) {
        if (!Double.isFinite(value) || value == 0) {
            return toChars(value);                       // the specials need no folding at all
        }
        char[] work = new char[BUFFER_LENGTH];
        long[] pair = new long[Zmij.BUFFER_SLOTS];
        ExactDoubleDecimal.generate(Math.abs(value), pair);
        int o = 0;
        if (value < 0) {
            work[o++] = '-';
        }
        return new String(work, 0, compose(work, o, pair[0], (int) pair[1]));
    }

    // ----------------------------------------------------------------------------------- sizing

    /**
     * Number of characters {@link #toChars(double)} yields for {@code value}, without laying any
     * of it out. Sizing runs the same fold and asks the same notation question that writing does --
     * see {@link #notationOf} and {@link #bodyWidth} -- so a column width cannot disagree with the
     * text that later fills it. Formatted output asks this once per number while measuring columns,
     * before it is known whether the value will be rendered at all.
     */
    public static int canonicalLength(double value) {
        long[] pair = new long[Zmij.BUFFER_SLOTS];
        return widthOf(value, pair);
    }

    /** As {@link #canonicalLength(double)}, folding through a caller-owned workspace. */
    public static int canonicalLength(double value, Scratch scratch) {
        return widthOf(value, scratch.significandAndExponent);
    }

    /** The width proper, folding into a caller-supplied pair so nothing here allocates. */
    private static int widthOf(double value, long[] pair) {
        if (Double.isNaN(value)) return 3;                                   // "NaN"
        if (value == Double.POSITIVE_INFINITY) return 8;                     // "Infinity"
        if (value == Double.NEGATIVE_INFINITY) return 9;                     // "-Infinity"
        // As in toChars: negative zero carries a sign even though -0.0 < 0 compares false.
        int sign = Double.doubleToRawLongBits(value) < 0 ? 1 : 0;
        if (value == 0) return sign + 3;                                     // "0.0", "-0.0"
        double magnitude = Math.abs(value);
        if (fastPath(magnitude)) {
            return sign + digitCount((long) magnitude) + 2;                   // "<digits>.0"
        }
        shortestOf(magnitude, pair);
        int digits = digitCount(pair[0]);
        int point = digits + (int) pair[1];
        return sign + bodyWidth(notationOf(digits, point), digits, point);
    }

    /** Decimal digits of a positive value. */
    private static int digitCount(long value) {
        int digits = 1;
        while (value >= 10) {
            value /= 10;
            digits++;
        }
        return digits;
    }
}
