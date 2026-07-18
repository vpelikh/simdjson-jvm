package org.simdjson.generic;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Correctly-rounded binary64 parsing for numbers with more than 19 significant digits.
 *
 * <p>1:1 port of the C++ {@code simdjson::internal::from_chars}
 * ({@code src/from_chars.cpp}), itself based on Google's Wuffs library (APL 2.0) and
 * credited to Nigel Tao / Ken Thompson. This is a fallback that should almost never be
 * called in real life: it only runs when the fast {@code NumberParsing} path encounters
 * more than 19 significant digits.
 *
 * <p>It accepts a JSON numeric token (already validated against the grammar) beginning at
 * an offset in a {@code MemorySegment} and returns the correctly rounded {@code double}.
 */
public final class FromChars {

    private static final int MAX_DIGITS = 768;
    private static final int DECIMAL_POINT_RANGE = 2047;

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    private FromChars() {
        // static utility
    }

    /** Binary format parameters for {@code double}. */
    private static final int MANTISSA_EXPLICIT_BITS = 52;
    private static final int MINIMUM_EXPONENT = -1023;
    private static final int INFINITE_POWER = 0x7FF;
    private static final int SIGN_INDEX = 63;

    private static boolean isInteger(int c) {
        return c >= '0' && c <= '9';
    }

    private static int ubyte(MemorySegment s, long off) {
        return s.get(BYTE, off) & 0xff;
    }

    /** Raw decimal representation collected by {@code parse_decimal}. */
    private static final class Decimal {
        int numDigits;
        int decimalPoint;
        boolean negative;
        boolean truncated;
        final byte[] digits = new byte[MAX_DIGITS];
    }

    /** The mantissa and exponent of a parsed binary float. */
    private static final class AdjustedMantissa {
        long mantissa;
        int power2;
    }

    /**
     * Parse a decimal from {@code p} (an offset that is advanced past the token).
     * Port of {@code parse_decimal(const char *&p)}. The source must be padded.
     */
    private static Decimal parseDecimal(MemorySegment src, LongRef p) {
        Decimal answer = new Decimal();
        answer.negative = ubyte(src, p.val) == '-';
        int first = ubyte(src, p.val);
        if (first == '-' || first == '+') {
            p.val++;
        }

        while (ubyte(src, p.val) == '0') {
            p.val++;
        }
        while (isInteger(ubyte(src, p.val))) {
            if (answer.numDigits < MAX_DIGITS) {
                answer.digits[answer.numDigits] = (byte) (ubyte(src, p.val) - '0');
            }
            answer.numDigits++;
            p.val++;
        }
        if (ubyte(src, p.val) == '.') {
            p.val++;
            long firstAfterPeriod = p.val;
            // If we have not yet encountered a zero, we have to skip it as well.
            if (answer.numDigits == 0) {
                while (ubyte(src, p.val) == '0') {
                    p.val++;
                }
            }
            while (isInteger(ubyte(src, p.val))) {
                if (answer.numDigits < MAX_DIGITS) {
                    answer.digits[answer.numDigits] = (byte) (ubyte(src, p.val) - '0');
                }
                answer.numDigits++;
                p.val++;
            }
            answer.decimalPoint = (int) (firstAfterPeriod - p.val);
        }
        if (answer.numDigits > 0) {
            long preverse = p.val - 1;
            int trailingZeros = 0;
            int c = ubyte(src, preverse);
            while (c == '0' || c == '.') {
                if (c == '0') {
                    trailingZeros++;
                }
                preverse--;
                c = ubyte(src, preverse);
            }
            answer.decimalPoint += answer.numDigits;
            answer.numDigits -= trailingZeros;
        }
        if (answer.numDigits > MAX_DIGITS) {
            answer.numDigits = MAX_DIGITS;
            answer.truncated = true;
        }
        int pe = ubyte(src, p.val);
        if (pe == 'e' || pe == 'E') {
            p.val++;
            boolean negExp = false;
            int e = ubyte(src, p.val);
            if (e == '-') {
                negExp = true;
                p.val++;
            } else if (e == '+') {
                p.val++;
            }
            int expNumber = 0; // exponential part
            while (isInteger(ubyte(src, p.val))) {
                int digit = ubyte(src, p.val) - '0';
                if (expNumber < 0x10000) {
                    expNumber = 10 * expNumber + digit;
                }
                p.val++;
            }
            answer.decimalPoint += (negExp ? -expNumber : expNumber);
        }
        return answer;
    }

    /**
     * Parse a decimal bounded by {@code end}. Port of
     * {@code parse_decimal(const char *&p, const char *end)}. Will not read at or beyond
     * {@code end}.
     */
    private static Decimal parseDecimal(MemorySegment src, LongRef p, long end) {
        Decimal answer = new Decimal();
        if (p.val == end) {
            return answer; // should never happen
        }
        answer.negative = ubyte(src, p.val) == '-';
        int first = ubyte(src, p.val);
        if (first == '-' || first == '+') {
            p.val++;
        }

        while (p.val != end && ubyte(src, p.val) == '0') {
            p.val++;
        }
        while (p.val != end && isInteger(ubyte(src, p.val))) {
            if (answer.numDigits < MAX_DIGITS) {
                answer.digits[answer.numDigits] = (byte) (ubyte(src, p.val) - '0');
            }
            answer.numDigits++;
            p.val++;
        }
        if (p.val != end && ubyte(src, p.val) == '.') {
            p.val++;
            if (p.val == end) {
                return answer; // should never happen
            }
            long firstAfterPeriod = p.val;
            if (answer.numDigits == 0) {
                while (ubyte(src, p.val) == '0') {
                    p.val++;
                }
            }
            while (p.val != end && isInteger(ubyte(src, p.val))) {
                if (answer.numDigits < MAX_DIGITS) {
                    answer.digits[answer.numDigits] = (byte) (ubyte(src, p.val) - '0');
                }
                answer.numDigits++;
                p.val++;
            }
            answer.decimalPoint = (int) (firstAfterPeriod - p.val);
        }
        if (answer.numDigits > 0) {
            long preverse = p.val - 1;
            int trailingZeros = 0;
            int c = ubyte(src, preverse);
            while (c == '0' || c == '.') {
                if (c == '0') {
                    trailingZeros++;
                }
                preverse--;
                c = ubyte(src, preverse);
            }
            answer.decimalPoint += answer.numDigits;
            answer.numDigits -= trailingZeros;
        }
        if (answer.numDigits > MAX_DIGITS) {
            answer.numDigits = MAX_DIGITS;
            answer.truncated = true;
        }
        if (p.val != end && (ubyte(src, p.val) == 'e' || ubyte(src, p.val) == 'E')) {
            p.val++;
            if (p.val == end) {
                return answer; // should never happen
            }
            boolean negExp = false;
            int e = ubyte(src, p.val);
            if (e == '-') {
                negExp = true;
                p.val++;
            } else if (e == '+') {
                p.val++;
            }
            int expNumber = 0;
            while (p.val != end && isInteger(ubyte(src, p.val))) {
                int digit = ubyte(src, p.val) - '0';
                if (expNumber < 0x10000) {
                    expNumber = 10 * expNumber + digit;
                }
                p.val++;
            }
            answer.decimalPoint += (negExp ? -expNumber : expNumber);
        }
        return answer;
    }

    /** Remove all final zeroes ({@code trim}). */
    private static void trim(Decimal h) {
        while (h.numDigits > 0 && h.digits[h.numDigits - 1] == 0) {
            h.numDigits--;
        }
    }

    // The left-shift table. Each 16-bit entry x packs: top 5 bits (x>>11) = new digits,
    // bottom 11 bits (x & 0x7FF) = pow5 offset.
    private static final int[] NUMBER_OF_DIGITS_DECIMAL_LEFT_SHIFT_TABLE = {
            0x0000, 0x0800, 0x0801, 0x0803, 0x1006, 0x1009, 0x100D, 0x1812, 0x1817,
            0x181D, 0x2024, 0x202B, 0x2033, 0x203C, 0x2846, 0x2850, 0x285B, 0x3067,
            0x3073, 0x3080, 0x388E, 0x389C, 0x38AB, 0x38BB, 0x40CC, 0x40DD, 0x40EF,
            0x4902, 0x4915, 0x4929, 0x513E, 0x5153, 0x5169, 0x5180, 0x5998, 0x59B0,
            0x59C9, 0x61E3, 0x61FD, 0x6218, 0x6A34, 0x6A50, 0x6A6D, 0x6A8B, 0x72AA,
            0x72C9, 0x72E9, 0x7B0A, 0x7B2B, 0x7B4D, 0x8370, 0x8393, 0x83B7, 0x83DC,
            0x8C02, 0x8C28, 0x8C4F, 0x9477, 0x949F, 0x94C8, 0x9CF2, 0x051C, 0x051C,
            0x051C, 0x051C,
    };

    /** The powers of five table for decimal left shift. */
    private static final byte[] LEFT_SHIFT_POWERS_OF_5 = buildLeftShiftPowersOf5();

    private static byte[] buildLeftShiftPowersOf5() {
        // Extracted verbatim from from_chars.cpp.
        String s =
                "5,2,5,1,2,5,6,2,5,3,1,2,5,1,5,6,2,5,7,8,1,2,5,"
                + "3,9,0,6,2,5,1,9,5,3,1,2,5,9,7,6,5,6,2,5,4,8,8,"
                + "2,8,1,2,5,2,4,4,1,4,0,6,2,5,1,2,2,0,7,0,3,1,2,"
                + "5,6,1,0,3,5,1,5,6,2,5,3,0,5,1,7,5,7,8,1,2,5,1,"
                + "5,2,5,8,7,8,9,0,6,2,5,7,6,2,9,3,9,4,5,3,1,2,5,"
                + "3,8,1,4,6,9,7,2,6,5,6,2,5,1,9,0,7,3,4,8,6,3,2,"
                + "8,1,2,5,9,5,3,6,7,4,3,1,6,4,0,6,2,5,4,7,6,8,3,"
                + "7,1,5,8,2,0,3,1,2,5,2,3,8,4,1,8,5,7,9,1,0,1,5,"
                + "6,2,5,1,1,9,2,0,9,2,8,9,5,5,0,7,8,1,2,5,5,9,6,"
                + "0,4,6,4,4,7,7,5,3,9,0,6,2,5,2,9,8,0,2,3,2,2,3,"
                + "8,7,6,9,5,3,1,2,5,1,4,9,0,1,1,6,1,1,9,3,8,4,7,"
                + "6,5,6,2,5,7,4,5,0,5,8,0,5,9,6,9,2,3,8,2,8,1,2,"
                + "5,3,7,2,5,2,9,0,2,9,8,4,6,1,9,1,4,0,6,2,5,1,8,"
                + "6,2,6,4,5,1,4,9,2,3,0,9,5,7,0,3,1,2,5,9,3,1,3,"
                + "2,2,5,7,4,6,1,5,4,7,8,5,1,5,6,2,5,4,6,5,6,6,1,"
                + "2,8,7,3,0,7,7,3,9,2,5,7,8,1,2,5,2,3,2,8,3,0,6,"
                + "4,3,6,5,3,8,6,9,6,2,8,9,0,6,2,5,1,1,6,4,1,5,3,"
                + "2,1,8,2,6,9,3,4,8,1,4,4,5,3,1,2,5,5,8,2,0,7,6,"
                + "6,0,9,1,3,4,6,7,4,0,7,2,2,6,5,6,2,5,2,9,1,0,3,"
                + "8,3,0,4,5,6,7,3,3,7,0,3,6,1,3,2,8,1,2,5,1,4,5,"
                + "5,1,9,1,5,2,2,8,3,6,6,8,5,1,8,0,6,6,4,0,6,2,5,"
                + "7,2,7,5,9,5,7,6,1,4,1,8,3,4,2,5,9,0,3,3,2,0,3,"
                + "1,2,5,3,6,3,7,9,7,8,8,0,7,0,9,1,7,1,2,9,5,1,6,"
                + "6,0,1,5,6,2,5,1,8,1,8,9,8,9,4,0,3,5,4,5,8,5,6,"
                + "4,7,5,8,3,0,0,7,8,1,2,5,9,0,9,4,9,4,7,0,1,7,7,"
                + "2,9,2,8,2,3,7,9,1,5,0,3,9,0,6,2,5,4,5,4,7,4,7,"
                + "3,5,0,8,8,6,4,6,4,1,1,8,9,5,7,5,1,9,5,3,1,2,5,"
                + "2,2,7,3,7,3,6,7,5,4,4,3,2,3,2,0,5,9,4,7,8,7,5,"
                + "9,7,6,5,6,2,5,1,1,3,6,8,6,8,3,7,7,2,1,6,1,6,0,"
                + "2,9,7,3,9,3,7,9,8,8,2,8,1,2,5,5,6,8,4,3,4,1,8,"
                + "8,6,0,8,0,8,0,1,4,8,6,9,6,8,9,9,4,1,4,0,6,2,5,"
                + "2,8,4,2,1,7,0,9,4,3,0,4,0,4,0,0,7,4,3,4,8,4,4,"
                + "9,7,0,7,0,3,1,2,5,1,4,2,1,0,8,5,4,7,1,5,2,0,2,"
                + "0,0,3,7,1,7,4,2,2,4,8,5,3,5,1,5,6,2,5,7,1,0,5,"
                + "4,2,7,3,5,7,6,0,1,0,0,1,8,5,8,7,1,1,2,4,2,6,7,"
                + "5,7,8,1,2,5,3,5,5,2,7,1,3,6,7,8,8,0,0,5,0,0,9,"
                + "2,9,3,5,5,6,2,1,3,3,7,8,9,0,6,2,5,1,7,7,6,3,5,"
                + "6,8,3,9,4,0,0,2,5,0,4,6,4,6,7,7,8,1,0,6,6,8,9,"
                + "4,5,3,1,2,5,8,8,8,1,7,8,4,1,9,7,0,0,1,2,5,2,3,"
                + "2,3,3,8,9,0,5,3,3,4,4,7,2,6,5,6,2,5,4,4,4,0,8,"
                + "9,2,0,9,8,5,0,0,6,2,6,1,6,1,6,9,4,5,2,6,6,7,2,"
                + "3,6,3,2,8,1,2,5,2,2,2,0,4,4,6,0,4,9,2,5,0,3,1,"
                + "3,0,8,0,8,4,7,2,6,3,3,3,6,1,8,1,6,4,0,6,2,5,1,"
                + "1,1,0,2,2,3,0,2,4,6,2,5,1,5,6,5,4,0,4,2,3,6,3,"
                + "1,6,6,8,0,9,0,8,2,0,3,1,2,5,5,5,5,1,1,1,5,1,2,"
                + "3,1,2,5,7,8,2,7,0,2,1,1,8,1,5,8,3,4,0,4,5,4,1,"
                + "0,1,5,6,2,5,2,7,7,5,5,5,7,5,6,1,5,6,2,8,9,1,3,"
                + "5,1,0,5,9,0,7,9,1,7,0,2,2,7,0,5,0,7,8,1,2,5,1,"
                + "3,8,7,7,7,8,7,8,0,7,8,1,4,4,5,6,7,5,5,2,9,5,3,"
                + "9,5,8,5,1,1,3,5,2,5,3,9,0,6,2,5,6,9,3,8,8,9,3,"
                + "9,0,3,9,0,7,2,2,8,3,7,7,6,4,7,6,9,7,9,2,5,5,6,"
                + "7,6,2,6,9,5,3,1,2,5,3,4,6,9,4,4,6,9,5,1,9,5,3,"
                + "6,1,4,1,8,8,8,2,3,8,4,8,9,6,2,7,8,3,8,1,3,4,7,"
                + "6,5,6,2,5,1,7,3,4,7,2,3,4,7,5,9,7,6,8,0,7,0,9,"
                + "4,4,1,1,9,2,4,4,8,1,3,9,1,9,0,6,7,3,8,2,8,1,2,"
                + "5,8,6,7,3,6,1,7,3,7,9,8,8,4,0,3,5,4,7,2,0,5,9,"
                + "6,2,2,4,0,6,9,5,9,5,3,3,6,9,1,4,0,6,2,5";
        String[] parts = s.split(",");
        byte[] out = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = (byte) Integer.parseInt(parts[i].trim());
        }
        return out;
    }

    /** {@code number_of_digits_decimal_left_shift}. */
    private static int numberOfDigitsDecimalLeftShift(Decimal h, int shift) {
        shift &= 63;
        int xA = NUMBER_OF_DIGITS_DECIMAL_LEFT_SHIFT_TABLE[shift];
        int xB = NUMBER_OF_DIGITS_DECIMAL_LEFT_SHIFT_TABLE[shift + 1];
        int numNewDigits = xA >> 11;
        int pow5A = 0x7FF & xA;
        int pow5B = 0x7FF & xB;
        int i = 0;
        int n = pow5B - pow5A;
        for (; i < n; i++) {
            if (i >= h.numDigits) {
                return numNewDigits - 1;
            } else if (h.digits[i] == LEFT_SHIFT_POWERS_OF_5[pow5A + i]) {
                continue;
            } else if (h.digits[i] < LEFT_SHIFT_POWERS_OF_5[pow5A + i]) {
                return numNewDigits - 1;
            } else {
                return numNewDigits;
            }
        }
        return numNewDigits;
    }

    /** {@code round}: round {@code h} to the nearest integer mantissa. */
    private static long round(Decimal h) {
        if (h.numDigits == 0 || h.decimalPoint < 0) {
            return 0;
        } else if (h.decimalPoint > 18) {
            return -1L; // UINT64_MAX
        }
        int dp = h.decimalPoint;
        long n = 0;
        for (int i = 0; i < dp; i++) {
            n = (10 * n) + ((i < h.numDigits) ? (h.digits[i] & 0xff) : 0);
        }
        boolean roundUp = false;
        if (dp < h.numDigits) {
            roundUp = (h.digits[dp] & 0xff) >= 5;
            if ((h.digits[dp] & 0xff) == 5 && (dp + 1 == h.numDigits)) {
                roundUp = h.truncated || ((dp > 0) && ((1 & h.digits[dp - 1]) != 0));
            }
        }
        if (roundUp) {
            n++;
        }
        return n;
    }

    /** Compute {@code h * 2^-shift} ({@code decimal_left_shift}). */
    @SuppressWarnings("suspicious-name")
    private static void decimalLeftShift(Decimal h, int shift) {
        if (h.numDigits == 0) {
            return;
        }
        int numNewDigits = numberOfDigitsDecimalLeftShift(h, shift);
        int readIndex = h.numDigits - 1;
        int writeIndex = h.numDigits - 1 + numNewDigits;
        long n = 0;

        while (readIndex >= 0) {
            // n is a uint64_t in C++: the accumulation deliberately overflows (wraps mod 2^64)
            // and the division/remainder are unsigned in C++. Java's long wraps identically, but
            // the division must be unsigned.
            n += (long) (h.digits[readIndex] & 0xff) << shift;
            long quotient = Long.divideUnsigned(n, 10);
            long remainder = Long.remainderUnsigned(n, 10);
            if (writeIndex < MAX_DIGITS) {
                h.digits[writeIndex] = (byte) remainder;
            } else if (remainder > 0) {
                h.truncated = true;
            }
            n = quotient;
            writeIndex--;
            readIndex--;
        }
        while (n != 0) {
            long quotient = Long.divideUnsigned(n, 10);
            long remainder = Long.remainderUnsigned(n, 10);
            if (writeIndex < MAX_DIGITS) {
                h.digits[writeIndex] = (byte) remainder;
            } else if (remainder > 0) {
                h.truncated = true;
            }
            n = quotient;
            writeIndex--;
        }
        h.numDigits += numNewDigits;
        if (h.numDigits > MAX_DIGITS) {
            h.numDigits = MAX_DIGITS;
        }
        h.decimalPoint += numNewDigits;
        trim(h);
    }

    /** Compute {@code h * 2^shift} ({@code decimal_right_shift}). */
    private static void decimalRightShift(Decimal h, int shift) {
        int readIndex = 0;
        int writeIndex = 0;

        // n is a uint64_t in C++; the 10*n accumulation can overflow past 2^63, so all right
        // shifts must be logical (>>>) to match C++'s unsigned >>.
        long n = 0;

        while (n >>> shift == 0) {
            if (readIndex < h.numDigits) {
                n = (10 * n) + (h.digits[readIndex++] & 0xff);
            } else if (n == 0) {
                return;
            } else {
                while (n >>> shift == 0) {
                    n = 10 * n;
                    readIndex++;
                }
                break;
            }
        }
        h.decimalPoint -= (readIndex - 1);
        if (h.decimalPoint < -DECIMAL_POINT_RANGE) { // it is zero
            h.numDigits = 0;
            h.decimalPoint = 0;
            h.negative = false;
            h.truncated = false;
            return;
        }
        long mask = (1L << shift) - 1;
        while (readIndex < h.numDigits) {
            byte newDigit = (byte) (n >>> shift);
            n = (10 * (n & mask)) + (h.digits[readIndex++] & 0xff);
            h.digits[writeIndex++] = newDigit;
        }
        while (n != 0) {
            byte newDigit = (byte) (n >>> shift);
            n = 10 * (n & mask);
            if (writeIndex < MAX_DIGITS) {
                h.digits[writeIndex++] = newDigit;
            } else if ((newDigit & 0xff) > 0) {
                h.truncated = true;
            }
        }
        h.numDigits = writeIndex;
        trim(h);
    }

    /** The powers of ten to use for shifting: {@code powers[19]}. */
    private static final int[] POWERS = {
            0, 3, 6, 9, 13, 16, 19, 23, 26, 29,
            33, 36, 39, 43, 46, 49, 53, 56, 59,
    };

    /** {@code compute_float}: convert {@code d} into an {@link AdjustedMantissa}. */
    private static AdjustedMantissa computeFloat(Decimal d) {
        AdjustedMantissa answer = new AdjustedMantissa();
        if (d.numDigits == 0) {
            return answer; // zero
        }
        // Guard against excessive decimal point values (they cause long runtimes).
        if (d.decimalPoint < -324) {
            return answer; // something smaller than 1e-324 -> zero
        } else if (d.decimalPoint >= 310) {
            answer.power2 = INFINITE_POWER;
            answer.mantissa = 0;
            return answer;
        }

        int maxShift = 60;
        int numPowers = 19;
        int exp2 = 0;
        while (d.decimalPoint > 0) {
            int n = d.decimalPoint;
            int shift = (n < numPowers) ? POWERS[n] : maxShift;
            decimalRightShift(d, shift);
            if (d.decimalPoint < -DECIMAL_POINT_RANGE) {
                return answer; // zero
            }
            exp2 += shift;
        }
        // We shift left toward [1/2 ... 1].
        while (d.decimalPoint <= 0) {
            int shift;
            if (d.decimalPoint == 0) {
                if ((d.digits[0] & 0xff) >= 5) {
                    break;
                }
                shift = ((d.digits[0] & 0xff) < 2) ? 2 : 1;
            } else {
                int n = -d.decimalPoint;
                shift = (n < numPowers) ? POWERS[n] : maxShift;
            }
            decimalLeftShift(d, shift);
            if (d.decimalPoint > DECIMAL_POINT_RANGE) {
                answer.power2 = 0xFF;
                answer.mantissa = 0;
                return answer;
            }
            exp2 -= shift;
        }
        // We are now in [1/2 ... 1] but the binary format uses [1 ... 2].
        exp2--;
        while ((MINIMUM_EXPONENT + 1) > exp2) {
            int n = (MINIMUM_EXPONENT + 1) - exp2;
            if (n > maxShift) {
                n = maxShift;
            }
            decimalRightShift(d, n);
            exp2 += n;
        }
        if ((exp2 - MINIMUM_EXPONENT) >= INFINITE_POWER) {
            answer.power2 = INFINITE_POWER;
            answer.mantissa = 0;
            return answer;
        }

        int mantissaSizeInBits = MANTISSA_EXPLICIT_BITS + 1;
        decimalLeftShift(d, mantissaSizeInBits);

        long mantissa = round(d);
        // Possible overflow: shift back.
        if (mantissa >= (1L << mantissaSizeInBits)) {
            decimalRightShift(d, 1);
            exp2 += 1;
            mantissa = round(d);
            if ((exp2 - MINIMUM_EXPONENT) >= INFINITE_POWER) {
                answer.power2 = INFINITE_POWER;
                answer.mantissa = 0;
                return answer;
            }
        }
        answer.power2 = exp2 - MINIMUM_EXPONENT;
        if (mantissa < (1L << MANTISSA_EXPLICIT_BITS)) {
            answer.power2--;
        }
        answer.mantissa = mantissa & ((1L << MANTISSA_EXPLICIT_BITS) - 1);
        return answer;
    }

    /** A mutable long reference. */
    private static final class LongRef {
        long val;

        LongRef(long val) {
            this.val = val;
        }
    }

    private static AdjustedMantissa parseLongMantissa(MemorySegment src, long off) {
        Decimal d = parseDecimal(src, new LongRef(off));
        return computeFloat(d);
    }

    private static AdjustedMantissa parseLongMantissa(MemorySegment src, long off, long end) {
        Decimal d = parseDecimal(src, new LongRef(off), end);
        return computeFloat(d);
    }

    /** Port of {@code from_chars(const char *first)}. The source must be padded. */
    public static double fromChars(MemorySegment src, long off) {
        boolean negative = ubyte(src, off) == '-';
        if (negative) {
            off++;
        }
        AdjustedMantissa am = parseLongMantissa(src, off);
        long word = am.mantissa;
        word |= (long) am.power2 << MANTISSA_EXPLICIT_BITS;
        if (negative) {
            word |= 1L << SIGN_INDEX;
        }
        return Double.longBitsToDouble(word);
    }

    /** Port of {@code from_chars(const char *first, const char *end)}. */
    public static double fromChars(MemorySegment src, long off, long end) {
        boolean negative = ubyte(src, off) == '-';
        if (negative) {
            off++;
        }
        AdjustedMantissa am = parseLongMantissa(src, off, end);
        long word = am.mantissa;
        word |= (long) am.power2 << MANTISSA_EXPLICIT_BITS;
        if (negative) {
            word |= 1L << SIGN_INDEX;
        }
        return Double.longBitsToDouble(word);
    }
}