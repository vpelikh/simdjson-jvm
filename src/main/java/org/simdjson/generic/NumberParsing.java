package org.simdjson.generic;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.generic.stage2.TapeWriter;
import org.simdjson.internal.JsonCharUtilsTables;
import org.simdjson.internal.NumberParsingTables;
import org.simdjson.internal.Value128;
import org.simdjson.ondemand.NumberType;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Parses numbers out of a JSON document and appends them to the tape.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::numberparsing}
 * ({@code include/simdjson/generic/numberparsing.h}), using the scalar (fallback)
 * SWAR digit fast-path from {@code include/simdjson/fallback/numberparsing_defs.h}.
 *
 * <p>The central entry point used by stage 2 is {@link #parseNumber(MemorySegment, long, TapeWriter)},
 * which inspects the bytes at {@code src}, decides whether the token is a signed integer,
 * an unsigned integer, a double, or a big integer, and appends the appropriate tape entry
 * to the given {@link TapeWriter}. Numbers with a long mantissa (over 19 significant
 * digits) fall back to the correctly-rounded {@link FromChars} parser.
 *
 * <p><b>Allocation-free fast path.</b> Mirroring the C++ function's use of plain local
 * variables (never heap-allocated intermediate "by-reference" objects), the hot integer
 * parsing loop keeps the accumulator as a primitive {@code long} and only the rare float
 * path touches helper methods. A failure of {@code compute_float_64} is communicated with
 * a {@link Double#NaN} sentinel rather than a boxed {@code Double} or an allocation.
 *
 * <p>The DOM value-accessor helpers ({@code parse_unsigned}, {@code parse_integer},
 * {@code parse_double}, {@code is_integer}, {@code get_number_type}, ...) live in the
 * same C++ file but belong to the DOM consumption layer and are not yet ported.
 */
public final class NumberParsing {

    /** {@code 2^53 - 1}: the largest integer exactly representable as a double. */
    private static final long MAX_SAFE_DOUBLE = 9007199254740991L;
    /** {@code INT64_MAX} as an unsigned value ({@code 0x7FFF_FFFF_FFFF_FFFF}). */
    private static final long INT64_MAX = Long.MAX_VALUE;

    private NumberParsing() {
        // static utility
    }

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** Read the byte at {@code off} as an unsigned value. */
    private static int ubyte(MemorySegment src, long off) {
        return src.get(BYTE, off) & 0xff;
    }

    /**
     * Read 8 bytes at {@code off} as a little-endian {@code long}, byte-by-byte (a
     * {@code memcpy}). This mirrors the C++ {@code memcpy(&val, chars, 8)} in
     * {@code is_made_of_eight_digits_fast} / {@code parse_eight_digits_unrolled} and works
     * on any (heap or native) segment regardless of alignment.
     */
    private static long getLongUnaligned(MemorySegment src, long off) {
        // One unaligned native-endian 8-byte load, replicating C++ memcpy(&val, chars, 8) in
        // is_made_of_eight_digits_fast / parse_eight_digits_unrolled. Native byte order matches
        // the little-endian byte assembly on little-endian hosts, which is exactly where the SWAR
        // fast path applies (C++ guards SIMDJSON_SWAR_NUMBER_PARSING on little-endian).
        return src.get(ValueLayout.JAVA_LONG_UNALIGNED, off);
    }

    /** Check quickly whether the 8 chars at {@code off} are all digits ({@code is_made_of_eight_digits_fast}). */
    private static boolean isMadeOfEightDigitsFast(MemorySegment src, long off) {
        long val = getLongUnaligned(src, off);
        return (((val & 0xF0F0F0F0F0F0F0F0L)
                | (((val + 0x0606060606060606L) & 0xF0F0F0F0F0F0F0F0L) >>> 4))
                == 0x3333333333333333L);
    }

    /** Parse 8 digits at {@code off} fully unrolled ({@code parse_eight_digits_unrolled}). */
    private static long parseEightDigitsUnrolled(MemorySegment src, long off) {
        long val = getLongUnaligned(src, off);
        val = (val & 0x0F0F0F0F0F0F0F0FL) * 2561L >>> 8;
        val = (val & 0x00FF00FF00FF00FFL) * 6553601L >>> 16;
        return (val & 0x0000FFFF0000FFFFL) * 42949672960001L >>> 32;
    }

    /** Read 4 bytes at {@code off} as a little-endian {@code int} (a {@code memcpy}). */
    private static int getIntUnaligned(MemorySegment src, long off) {
        return src.get(ValueLayout.JAVA_INT_UNALIGNED, off);
    }

    /**
     * Check quickly whether the 4 chars at {@code off} are all digits
     * ({@code is_made_of_four_digits_fast}). Reads up to 3 bytes past the digits, which the
     * padding covers.
     */
    private static boolean isMadeOfFourDigitsFast(MemorySegment src, long off) {
        int val = getIntUnaligned(src, off);
        return (((val + 0x46464646) | (val - 0x30303030)) & 0x80808080) == 0;
    }

    /**
     * Parse 4 digits at {@code off} ({@code parse_four_digits_unrolled}). Only valid when
     * {@link #isMadeOfFourDigitsFast} holds.
     */
    private static int parseFourDigitsUnrolled(MemorySegment src, long off) {
        int val = getIntUnaligned(src, off);
        val -= 0x30303030;
        val = (val * 10) + (val >>> 8);
        return (((val & 0x00FF00FF) * 0x00640001) >>> 16) & 0xFFFF;
    }

    /** Convert mantissa, exponent and sign bit into an {@code ieee64} double ({@code to_double}). */
    private static double toDouble(long mantissa, long realExponent, boolean negative) {
        mantissa &= ~(1L << 52);
        mantissa |= realExponent << 52;
        if (negative) {
            mantissa |= 1L << 63;
        }
        return Double.longBitsToDouble(mantissa);
    }

    /**
     * Attempt to compute {@code i * 10^power} exactly ({@code compute_float_64}).
     *
     * <p>Returns the correctly rounded double on success. On the (rare) failure path the
     * value would be infinite; because a JSON number can never be NaN, {@code NaN} is used
     * as a fail sentinel instead of allocating a boxed {@code Double}. The caller falls
     * back to {@code from_chars} when it sees NaN.
     *
     * <p>{@code power} must be within the power-of-ten table.
     */
    private static double computeFloat64(long power, long i, boolean negative) {
        // Java evaluates floating-point as IEEE 754 double (FLT_EVAL_METHOD == 0).
        // The C++ `i` is uint64_t, so the i <= 2^53-1 guard is unsigned: a mantissa above
        // Long.MAX_VALUE is negative as a Java long and must fall through to the exact path
        // instead of taking the (lossy for large i) fast path.
        if (-22 <= power && power <= 22 && Long.compareUnsigned(i, MAX_SAFE_DOUBLE) <= 0) {
            double d = (double) i; // lossless, 0 <= i <= 2^53 - 1
            if (power < 0) {
                d /= NumberParsingTables.POWER_OF_TEN[(int) -power];
            } else {
                d *= NumberParsingTables.POWER_OF_TEN[(int) power];
            }
            return negative ? -d : d;
        }

        // The fast path has failed; fall back on the slower path.
        if (i == 0) {
            return negative ? -0.0 : 0.0;
        }

        // exponent = 1024 + 63 + power + floor(log(5**power)/log(2))
        long exponent = (((152170L + 65536L) * power) >> 16) + 1024 + 63;

        // We want the most significant bit of i to be 1. Shift if needed.
        int lz = Long.numberOfLeadingZeros(i);
        i <<= lz;

        int index = 2 * (int) (power - NumberParsingTables.SMALLEST_POWER);

        // full_multiplication(i, power_of_five_128[index]) as primitive longs (no allocation).
        long firstProductLow = Value128.low(i, NumberParsingTables.POWER_OF_FIVE_128[index]);
        long firstProductHigh = Value128.high(i, NumberParsingTables.POWER_OF_FIVE_128[index]);

        // Unless the least significant 9 bits of the high part are all 1s, the most
        // significant 55 bits are exact. Otherwise, needs the truncated second product.
        if ((firstProductHigh & 0x1FF) == 0x1FF) {
            long secondProductHigh = Value128.high(i, NumberParsingTables.POWER_OF_FIVE_128[index + 1]);
            long newLow = firstProductLow + secondProductHigh;
            // The C++ code adds first, then tests for carry on the *unsigned* 64-bit words:
            //   firstproduct.low += secondproduct.high;
            //   if(secondproduct.high > firstproduct.low) { firstproduct.high++; }
            // The comparison must be unsigned (long comparison is signed in Java), otherwise a
            // low word above 2^63 is misread as negative and the carry is missed, giving a
            // 1-ULP error (e.g. 8167.8e46).
            if (Long.compareUnsigned(secondProductHigh, newLow) > 0) {
                firstProductHigh++; // carry
            }
            firstProductLow = newLow;
        }
        long lower = firstProductLow;
        long upper = firstProductHigh;

        long upperBit = upper >>> 63;
        long mantissa = upper >>> (upperBit + 9);
        lz += (int) (1 ^ upperBit);

        long realExponent = exponent - lz;
        if (realExponent <= 0) { // subnormal
            if (-realExponent + 1 >= 64) {
                return negative ? -0.0 : 0.0;
            }
            mantissa >>= -realExponent + 1;
            mantissa += mantissa & 1; // round up
            mantissa >>= 1;
            realExponent = (mantissa < (1L << 52)) ? 0 : 1;
            return toDouble(mantissa, realExponent, negative);
        }

        // Round to even.
        // C++ compares uint64_t lower <= 1, so the test is unsigned: a low word above 2^63
        // (negative as a Java long) must NOT satisfy it, or the round-to-even shortcut fires
        // spuriously and rounds the wrong way (e.g. 0.9622955394338841351).
        if ((Long.compareUnsigned(lower, 1) <= 0) && (power >= -4) && (power <= 23) && ((mantissa & 3) == 1)) {
            if ((mantissa << (upperBit + 64 - 53 - 2)) == upper) {
                mantissa &= ~1L; // do not round up
            }
        }

        mantissa += mantissa & 1;
        mantissa >>= 1;

        if (mantissa >= (1L << 53)) {
            // e.g. parsing 7.2057594037927933e+16
            mantissa = 1L << 52;
            realExponent++;
        }
        mantissa &= ~(1L << 52);

        if (realExponent > 2046) {
            // Infinite value: report failure via the NaN sentinel.
            return Double.NaN;
        }
        return toDouble(mantissa, realExponent, negative);
    }

    /**
     * Fallback floating-point parser (may be slow; the {@code from_chars} path).
     *
     * <p>The input must already have been validated against the JSON grammar. Returns the
     * parsed double, or {@link Double#NaN} if it is infinite (which simdjson rejects).
     */
    private static double parseFloatFallback(MemorySegment src, long off) {
        double d = FromChars.fromChars(src, off);
        // Reject infinite values portably (the extra parens avoid a MAX macro on Windows).
        if (d > Double.MAX_VALUE || d < -Double.MAX_VALUE) {
            return Double.NaN;
        }
        return d;
    }

    /**
     * Count the significant digits in the value, skipping leading zeros and a decimal point
     * ({@code significant_digits}). {@code startDigits} is an absolute offset.
     */
    private static long significantDigits(MemorySegment src, long startDigits, long digitCount) {
        long start = startDigits;
        while ((ubyte(src, start) == '0') || (ubyte(src, start) == '.')) {
            start++;
        }
        // we over-decrement by one when there is a '.'
        return digitCount - (start - startDigits);
    }

    /**
     * Write a float to the writer ({@code write_float}).
     *
     * @param srcOff       absolute offset of the start of the number
     * @param startDigits  absolute offset of the first digit
     * @param digitCount   number of characters parsed for the integer part
     */
    private static ErrorCode writeFloat(MemorySegment src, long srcOff, boolean negative, long i,
                                        long startDigits, long digitCount, long exponent, NumberTarget writer) {
        // Over 19 significant digits: chances are good that we had an overflow. This is
        // almost never going to get called.
        if (digitCount > 19 && significantDigits(src, startDigits, digitCount) > 19) {
            double d = parseFloatFallback(src, srcOff);
            if (Double.isNaN(d)) {
                return ErrorCode.NUMBER_ERROR;
            }
            writer.appendDouble(d);
            return ErrorCode.SUCCESS;
        }

        if (exponent < NumberParsingTables.SMALLEST_POWER || exponent > NumberParsingTables.LARGEST_POWER) {
            if (exponent < NumberParsingTables.SMALLEST_POWER || i == 0) {
                // E.g. Parse "-0.0e-999" into the same value as "-0.0". See signed zero.
                writer.appendDouble(negative ? -0.0 : 0.0);
                return ErrorCode.SUCCESS;
            } else {
                // We have, for sure, an infinite value and simdjson refuses to parse infinite values.
                return ErrorCode.NUMBER_ERROR;
            }
        }

        double d = computeFloat64(exponent, i, negative);
        if (Double.isNaN(d)) {
            // We are almost never going to get here.
            d = parseFloatFallback(src, srcOff);
            if (Double.isNaN(d)) {
                return ErrorCode.NUMBER_ERROR;
            }
        }
        writer.appendDouble(d);
        return ErrorCode.SUCCESS;
    }

    /**
     * Parse the number at {@code src} and append the appropriate entry to {@code writer}.
     *
     * <p>Port of {@code numberparsing::parse_number}. It is assumed that the number is
     * followed by a structural character or whitespace. If the entire document is a single
     * number, the caller must copy and pad it (see {@code visit_root_number}).
     *
     * <p>This method is allocation-free on every path: the integer accumulator and all the
     * decimal/exponent parsing use plain primitive {@code long} locals (mirroring the C++
     * {@code parse_number} function, which also uses stack locals throughout). No scratch
     * arrays or boxed values are ever allocated.
     *
     * @param src    the source buffer (must be padded)
     * @param srcOff the byte offset of the number
     * @param writer the tape writer to append to
     * @return the outcome
     */
    public static ErrorCode parseNumber(MemorySegment src, long srcOff, NumberTarget writer) {
        boolean negative = '-' == ubyte(src, srcOff);
        long p = srcOff + (negative ? 1 : 0);

        // Parse the integer part with a primitive accumulator (no allocation).
        long i = 0;
        long startDigits = p;
        // Consume 8 digits per iteration while the current 8 bytes are all digits (the C++
        // parse_integer SWAR loop). This replaces one guarded byte read per digit with a single
        // 8-byte load + SWAR check, which matters for integer-heavy inputs (numbers.json). The
        // value is accumulated modulo 2^64 exactly as the per-digit loop would overflow, so the
        // later digit-count / unsigned-range checks are unchanged.
        while (isMadeOfEightDigitsFast(src, p)) {
            i = i * 100000000L + parseEightDigitsUnrolled(src, p);
            p += 8;
        }
        while (true) {
            int c = ubyte(src, p);
            int digit = (c - '0') & 0xff;
            if (digit > 9) {
                break;
            }
            i = 10 * i + digit; // might overflow, handled later
            p++;
        }

        // No digits, or an integer that starts with 0 and has more than one digit, is an error.
        long digitCount = p - startDigits;
        if (digitCount == 0 || ('0' == ubyte(src, startDigits) && digitCount > 1)) {
            return ErrorCode.NUMBER_ERROR;
        }

        // Handle floats if there is a . or e (or both). Fully inlined with primitive locals, so
        // no scratch arrays/objects are allocated even on the float path (mirrors C++ locals).
        long exponent = 0;
        boolean isFloat = false;
        if ('.' == ubyte(src, p)) {
            isFloat = true;
            p++;
            long firstAfterPeriod = p;
            long acc = i;
            // this helps if we have lots of decimals (frequent enough).
            if (isMadeOfEightDigitsFast(src, p)) {
                acc = acc * 100000000L + parseEightDigitsUnrolled(src, p);
                p += 8;
            }
            // A 4 to 7 digit remainder is the common case once blocks of eight are gone: 15
            // fraction digits leave 7, and 17 leave 1 after two blocks.
            if (isMadeOfFourDigitsFast(src, p)) {
                acc = acc * 10000 + parseFourDigitsUnrolled(src, p);
                p += 4;
            }
            // Unrolling the first digit makes a small difference on some implementations.
            int c = ubyte(src, p);
            int digit = (c - '0') & 0xff;
            if (digit <= 9) {
                acc = 10 * acc + digit;
                p++;
            }
            while (true) {
                c = ubyte(src, p);
                digit = (c - '0') & 0xff;
                if (digit > 9) {
                    break;
                }
                acc = 10 * acc + digit;
                p++;
            }
            i = acc;
            exponent = firstAfterPeriod - p;
            // Decimal without digits (123.) is illegal.
            if (exponent == 0) {
                return ErrorCode.NUMBER_ERROR;
            }
            digitCount = p - startDigits; // used later to guard against overflows
        }
        if (('e' == ubyte(src, p)) || ('E' == ubyte(src, p))) {
            isFloat = true;
            p++;
            boolean negExp = '-' == ubyte(src, p);
            if (negExp || '+' == ubyte(src, p)) {
                p++; // Skip '-' or '+'
            }
            long startExp = p;
            long expNumber = 0;
            while (true) {
                int c = ubyte(src, p);
                int digit = (c - '0') & 0xff;
                if (digit > 9) {
                    break;
                }
                expNumber = 10 * expNumber + digit;
                p++;
            }
            // If there were no digits, it's an error.
            if (p == startExp) {
                return ErrorCode.NUMBER_ERROR;
            }
            // If there were more than 18 digits, we may have overflowed the integer.
            if (p > startExp + 18) {
                // Skip leading zeroes: 1e000000000000000000001 is technically valid.
                while (ubyte(src, startExp) == '0') {
                    startExp++;
                }
                // 19 digits could overflow int64_t; truncate to a large exponent.
                if (p > startExp + 18) {
                    expNumber = 999999999999999999L;
                }
            }
            exponent += (negExp ? -expNumber : expNumber);
        }
        if (isFloat) {
            boolean dirtyEnd = JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(src, p)];
            ErrorCode e = writeFloat(src, srcOff, negative, i, startDigits, digitCount, exponent, writer);
            if (e != ErrorCode.SUCCESS) {
                return e;
            }
            if (dirtyEnd) {
                return ErrorCode.NUMBER_ERROR;
            }
            return ErrorCode.SUCCESS;
        }

        // The longest negative 64-bit number is 19 digits; the longest positive is 20.
        long longestDigitCount = negative ? 19 : 20;
        if (digitCount > longestDigitCount) {
            return ErrorCode.BIGINT_ERROR;
        }
        if (digitCount == longestDigitCount) {
            if (negative) {
                // Anything negative above INT64_MAX+1 is invalid.
                if (Long.compareUnsigned(i, INT64_MAX + 1) > 0) {
                    return ErrorCode.BIGINT_ERROR;
                }
                writer.appendS64(~i + 1);
                if (JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(src, p)]) {
                    return ErrorCode.NUMBER_ERROR;
                }
                return ErrorCode.SUCCESS;
            } else if (ubyte(src, srcOff) != '1' || Long.compareUnsigned(i, INT64_MAX) <= 0) {
                return ErrorCode.BIGINT_ERROR;
            }
        }

        // Write unsigned if it does not fit in a signed integer.
        if (Long.compareUnsigned(i, INT64_MAX) > 0) {
            writer.appendU64(i);
        } else {
            writer.appendS64(negative ? (~i + 1) : i);
        }
        if (JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(src, p)]) {
            return ErrorCode.NUMBER_ERROR;
        }
        return ErrorCode.SUCCESS;
    }

    // ------------------------------------------------------------------
    // On-demand value-accessor helpers (consumer layer)
    //
    // In C++ these live in the same numberparsing.h, alongside the tape-writing
    // parse_number above, and are used by on-demand's value_iterator. They parse a
    // scalar number stored at a given byte offset of a buffer (returning an
    // ErrorCode rather than writing to the tape).
    // ------------------------------------------------------------------

    /**
     * The {@code integer_string_finisher} semantics: return {@code SUCCESS} if {@code c} is a
     * structural or whitespace character (a legal terminator of an integer token);
     * {@link ErrorCode#INCORRECT_TYPE} if the number token actually continues as a float
     * ({@code .}, {@code e} or {@code E}); otherwise {@link ErrorCode#NUMBER_ERROR}.
     */
    private static ErrorCode integerStringFinisher(int c) {
        if (JsonCharUtilsTables.structural_or_whitespace[c]) {
            return ErrorCode.SUCCESS;
        }
        if (c == '.' || c == 'e' || c == 'E') {
            return ErrorCode.INCORRECT_TYPE;
        }
        return ErrorCode.NUMBER_ERROR;
    }

    /**
     * The decimal digit value of {@code c}, or {@code -1} if {@code c} is not a digit
     * ({@code parse_digit}).
     */
    private static int parseDigit(int c) {
        int digit = (c - '0') & 0xff;
        return digit > 9 ? -1 : digit;
    }

    /**
     * Parse any number from 0 to 18,446,744,073,709,551,615 ({@code parse_unsigned}).
     *
     * @param buf the (padded) buffer
     * @param off byte offset of the number
     * @return the raw 64-bit pattern of the unsigned value on success
     * @throws SimdjsonError if the token is not a valid unsigned integer
     */
    public static long parseUnsigned(MemorySegment buf, long off) {
        long i = 0;
        long p = off;
        long startDigits = p;
        // Read four digits per iteration while available, then one at a time. Consumption of the
        // digits is capped at 16; the accumulator may overflow and is checked later.
        long swarEnd = p + 16;
        while (p < swarEnd && isMadeOfFourDigitsFast(buf, p)) {
            i = i * 10000 + parseFourDigitsUnrolled(buf, p);
            p += 4;
        }
        int d;
        while ((d = parseDigit(ubyte(buf, p))) >= 0) {
            i = 10 * i + d;
            p++;
        }
        long digitCount = p - startDigits;
        if (digitCount == 0 || digitCount > 20) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        if (ubyte(buf, startDigits) == '0' && digitCount > 1) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        ErrorCode f = integerStringFinisher(ubyte(buf, p));
        if (f != ErrorCode.SUCCESS) {
            throw new SimdjsonError(f);
        }
        if (digitCount == 20) {
            if (ubyte(buf, off) != '1' || Long.compareUnsigned(i, INT64_MAX) <= 0) {
                throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
            }
        }
        return i;
    }

    /** {@code parse_unsigned_in_string}: the number is inside a JSON string (off at the quote). */
    public static long parseUnsignedInString(MemorySegment buf, long off) {
        long i = 0;
        long p = off + 1;
        long startDigits = p;
        long swarEnd = p + 16;
        while (p < swarEnd && isMadeOfFourDigitsFast(buf, p)) {
            i = i * 10000 + parseFourDigitsUnrolled(buf, p);
            p += 4;
        }
        int d;
        while ((d = parseDigit(ubyte(buf, p))) >= 0) {
            i = 10 * i + d;
            p++;
        }
        long digitCount = p - startDigits;
        if (digitCount == 0 || digitCount > 20) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        if (ubyte(buf, startDigits) == '0' && digitCount > 1) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        if (ubyte(buf, p) != '"') {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        if (digitCount == 20) {
            if (ubyte(buf, off + 1) != '1' || Long.compareUnsigned(i, INT64_MAX) <= 0) {
                throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
            }
        }
        return i;
    }

    /**
     * Parse any number from -9,223,372,036,854,775,808 to 9,223,372,036,854,775,807
     * ({@code parse_integer}).
     */
    public static long parseInteger(MemorySegment buf, long off) {
        boolean negative = ubyte(buf, off) == '-';
        long p = off + (negative ? 1 : 0);
        long i = 0;
        long startDigits = p;
        long swarEnd = p + 16;
        while (p < swarEnd && isMadeOfFourDigitsFast(buf, p)) {
            i = i * 10000 + parseFourDigitsUnrolled(buf, p);
            p += 4;
        }
        int d;
        while ((d = parseDigit(ubyte(buf, p))) >= 0) {
            i = 10 * i + d;
            p++;
        }
        long digitCount = p - startDigits;
        long longest = 19;
        if (digitCount == 0 || digitCount > longest) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        if (ubyte(buf, startDigits) == '0' && digitCount > 1) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        ErrorCode f = integerStringFinisher(ubyte(buf, p));
        if (f != ErrorCode.SUCCESS) {
            throw new SimdjsonError(f);
        }
        // Negative numbers can go down to -INT64_MAX - 1; positive are limited to INT64_MAX.
        long limit = INT64_MAX + (negative ? 1 : 0); // wraps to Long.MIN_VALUE when negative
        if (Long.compareUnsigned(i, limit) > 0) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        return negative ? ~i + 1 : i;
    }

    /** {@code parse_integer_in_string}: the number is inside a JSON string (off at the quote). */
    public static long parseIntegerInString(MemorySegment buf, long off) {
        boolean negative = ubyte(buf, off + 1) == '-';
        long p = off + (negative ? 1 : 0) + 1;
        long i = 0;
        long startDigits = p;
        long swarEnd = p + 16;
        while (p < swarEnd && isMadeOfFourDigitsFast(buf, p)) {
            i = i * 10000 + parseFourDigitsUnrolled(buf, p);
            p += 4;
        }
        int d;
        while ((d = parseDigit(ubyte(buf, p))) >= 0) {
            i = 10 * i + d;
            p++;
        }
        long digitCount = p - startDigits;
        long longest = 19;
        if (digitCount == 0 || digitCount > longest) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        if (ubyte(buf, startDigits) == '0' && digitCount > 1) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        if (ubyte(buf, p) != '"') {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        long limit = INT64_MAX + (negative ? 1 : 0);
        if (Long.compareUnsigned(i, limit) > 0) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        return negative ? ~i + 1 : i;
    }

    /**
     * Parse a double ({@code parse_double}). The number must be followed by a structural or
     * whitespace character.
     */
    public static double parseDouble(MemorySegment buf, long off) {
        long srcOff = off;
        boolean negative = ubyte(buf, off) == '-';
        off += negative ? 1 : 0;

        long i = 0;
        long p = off;
        int dg;
        // Branch on the first integer digit: spelling the pointer update as a branch
        // hands it to the predictor instead of putting the load/compare/add on the critical path.
        if ((dg = parseDigit(ubyte(buf, p))) < 0) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        i = dg;
        p++;
        boolean leadingZero = (i == 0);
        while ((dg = parseDigit(ubyte(buf, p))) >= 0) {
            i = 10 * i + dg;
            p++;
        }
        if (leadingZero && p != off + 1) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }

        long exponent = 0;
        boolean overflow;
        if (ubyte(buf, p) == '.') {
            p++;
            long startDecimal = p;
            if ((ubyte(buf, p) - '0' & 0xff) > 9) {
                throw new SimdjsonError(ErrorCode.NUMBER_ERROR); // no decimal digits
            }
            while ((dg = parseDigit(ubyte(buf, p))) >= 0) {
                i = 10 * i + dg;
                p++;
            }
            exponent = -(p - startDecimal);
            overflow = p - srcOff - 1 > 19;
            if (overflow && leadingZero) {
                long startDigits = srcOff + 2;
                while (ubyte(buf, startDigits) == '0') {
                    startDigits++;
                }
                overflow = p - startDigits > 19;
            }
        } else {
            overflow = p - srcOff > 19;
        }

        if (ubyte(buf, p) == 'e' || ubyte(buf, p) == 'E') {
            p++;
            boolean expNeg = ubyte(buf, p) == '-';
            p += (expNeg || ubyte(buf, p) == '+') ? 1 : 0;
            long exp = 0;
            long startExp = p;
            while (true) {
                int c = ubyte(buf, p);
                int digit = (c - '0') & 0xff;
                if (digit > 9) {
                    break;
                }
                exp = 10 * exp + digit;
                p++;
            }
            // If there were no digits, it's an error.
            if (p - startExp == 0) {
                throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
            }
            // 20+ exp digits (e.g., 0e9999999999999999999999) are valid, but exp may have
            // wrapped around: leave such numbers to the fallback parser, which handles any
            // exponent length (same treatment as C++ numberparsing.h parse_double).
            overflow = overflow || p - startExp > 19;
            exponent += expNeg ? -exp : exp;
        }

        if (JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(buf, p)]) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        overflow = overflow
                || exponent < NumberParsingTables.SMALLEST_POWER
                || exponent > NumberParsingTables.LARGEST_POWER;

        double d;
        if (!overflow) {
            d = computeFloat64(exponent, i, negative);
            if (!Double.isNaN(d)) {
                return d;
            }
        }
        d = parseFloatFallback(buf, srcOff);
        if (Double.isNaN(d)) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        return d;
    }

    /** {@code parse_double_in_string}: the number is inside a JSON string (off at the quote). */
    public static double parseDoubleInString(MemorySegment buf, long off) {
        long srcOff = off;
        boolean negative = ubyte(buf, off + 1) == '-';
        off += (negative ? 1 : 0) + 1;

        long i = 0;
        long p = off;
        int dg;
        // Branch on the first integer digit: spelling the pointer update as a branch
        // hands it to the predictor instead of putting the load/compare/add on the critical path.
        if ((dg = parseDigit(ubyte(buf, p))) < 0) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        i = dg;
        p++;
        boolean leadingZero = (i == 0);
        while ((dg = parseDigit(ubyte(buf, p))) >= 0) {
            i = 10 * i + dg;
            p++;
        }
        if (leadingZero && p != off + 1) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }

        long exponent = 0;
        boolean overflow;
        if (ubyte(buf, p) == '.') {
            p++;
            long startDecimal = p;
            if ((ubyte(buf, p) - '0' & 0xff) > 9) {
                throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
            }
            while ((dg = parseDigit(ubyte(buf, p))) >= 0) {
                i = 10 * i + dg;
                p++;
            }
            exponent = -(p - startDecimal);
            overflow = p - off - 1 > 19;
            if (overflow && leadingZero) {
                long startDigits = off + 2;
                while (ubyte(buf, startDigits) == '0') {
                    startDigits++;
                }
                overflow = p - startDigits > 19;
            }
        } else {
            overflow = p - off > 19;
        }

        if (ubyte(buf, p) == 'e' || ubyte(buf, p) == 'E') {
            p++;
            boolean expNeg = ubyte(buf, p) == '-';
            p += (expNeg || ubyte(buf, p) == '+') ? 1 : 0;
            long exp = 0;
            long startExp = p;
            while (true) {
                int c = ubyte(buf, p);
                int digit = (c - '0') & 0xff;
                if (digit > 9) {
                    break;
                }
                exp = 10 * exp + digit;
                p++;
            }
            // If there were no digits, it's an error.
            if (p - startExp == 0) {
                throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
            }
            // 20+ exp digits (e.g., 0e9999999999999999999999) are valid, but exp may have
            // wrapped around: leave such numbers to the fallback parser, which handles any
            // exponent length (same treatment as C++ numberparsing.h parse_double).
            overflow = overflow || p - startExp > 19;
            exponent += expNeg ? -exp : exp;
        }

        if (ubyte(buf, p) != '"') {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }

        overflow = overflow
                || exponent < NumberParsingTables.SMALLEST_POWER
                || exponent > NumberParsingTables.LARGEST_POWER;
        double d;
        if (!overflow) {
            d = computeFloat64(exponent, i, negative);
            if (!Double.isNaN(d)) {
                return d;
            }
        }
        // Fall back starting at the opening quote, which parseFloatFallback handles (it
        // reads through to the end, ignoring the quote check done above).
        d = parseFloatFallback(buf, srcOff + 1);
        if (Double.isNaN(d)) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        return d;
    }

    /** Whether the number at {@code off} is negative ({@code is_negative}). */
    public static boolean isNegative(MemorySegment buf, long off) {
        return ubyte(buf, off) == '-';
    }

    /** Whether the number at {@code off} is an integer ({@code is_integer}). */
    public static boolean isInteger(MemorySegment buf, long off) {
        boolean negative = ubyte(buf, off) == '-';
        off += negative ? 1 : 0;
        long p = off;
        while ((ubyte(buf, p) - '0' & 0xff) <= 9) {
            p++;
        }
        if (p == off) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        return JsonCharUtilsTables.structural_or_whitespace[ubyte(buf, p)];
    }

    /**
     * Determine the number type as quickly as possible without fully parsing
     * ({@code get_number_type}).
     */
    public static NumberType getNumberType(MemorySegment buf, long off) {
        boolean negative = ubyte(buf, off) == '-';
        off += negative ? 1 : 0;
        long p = off;
        while ((ubyte(buf, p) - '0' & 0xff) <= 9) {
            p++;
        }
        long digitCount = p - off;
        if (p == off) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        if (JsonCharUtilsTables.structural_or_whitespace[ubyte(buf, p)]) {
            String smallerBigInteger = "9223372036854775808";
            if (digitCount > 20) {
                return NumberType.BIG_INTEGER;
            }
            if (negative) {
                if (digitCount > 19) {
                    return NumberType.BIG_INTEGER;
                }
                if (digitCount == 19) {
                    long c = compareDigits(buf, off, smallerBigInteger, 19);
                    if (c > 0) {
                        return NumberType.BIG_INTEGER;
                    }
                }
                return NumberType.SIGNED_INTEGER;
            }
            String twoToSixtyFour = "18446744073709551616";
            if (digitCount > 20
                    || (digitCount == 20 && compareDigits(buf, off, twoToSixtyFour, 20) >= 0)) {
                return NumberType.BIG_INTEGER;
            }
            if (digitCount == 20
                    || (digitCount >= 19 && compareDigits(buf, off, smallerBigInteger, 19) >= 0)) {
                return NumberType.UNSIGNED_INTEGER;
            }
            return NumberType.SIGNED_INTEGER;
        }
        return NumberType.FLOATING_POINT_NUMBER;
    }

    /** Compare {@code n} digits starting at byte {@code off} of {@code buf} with a digit string. */
    private static int compareDigits(MemorySegment buf, long off, String digits, int n) {
        for (int i = 0; i < n; i++) {
            int a = ubyte(buf, off + i) - '0';
            int b = digits.charAt(i) - '0';
            if (a != b) {
                return Integer.compare(a, b);
            }
        }
        return 0;
    }

    /** Whether the whole (root) token at {@code off}, of length {@code maxLen}, is an integer. */
    public static boolean checkIfInteger(MemorySegment buf, long off, long maxLen) {
        long srcEnd = off + maxLen;
        boolean negative = ubyte(buf, off) == '-';
        long p = off + (negative ? 1 : 0);
        if (p == srcEnd) {
            return false;
        }
        if (ubyte(buf, p) == '0') {
            p++;
            if (p == srcEnd) {
                return true;
            }
            return !JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(buf, p)];
        }
        while (p != srcEnd && (ubyte(buf, p) - '0' & 0xff) <= 9) {
            p++;
        }
        return p == srcEnd || !JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(buf, p)];
    }
}