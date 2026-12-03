package org.simdjson.internal;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ToCharsTest {
    private static void check(double value) {
        String actual = ToChars.toChars(value);
        assertEquals(String.valueOf(value), actual, () -> "bits=" + Long.toHexString(Double.doubleToRawLongBits(value)));
        assertEquals(Double.doubleToLongBits(value), Double.doubleToLongBits(Double.parseDouble(actual)));
    }

    private static void fallback(double value) {
        assertEquals(String.valueOf(value), ToChars.fallback(value),
                () -> "fallback bits=" + Long.toHexString(Double.doubleToRawLongBits(value)));
    }

    @Test void integerBoundariesAndRandom() {
        long[] boundaries = {Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MAX_VALUE, 0, 1, -1,
                9, 10, 99, 100, 101, 999, 1000, Integer.MIN_VALUE, Integer.MAX_VALUE};
        for (long value : boundaries) checkInteger(value);
        for (long p = 10; p <= 1_000_000_000_000_000_000L; p *= 10) {
            for (int d = -1; d <= 1; d++) { checkInteger(p + d); checkInteger(-p + d); }
            if (p == 1_000_000_000_000_000_000L) break;
        }
        Random random = new Random(13);
        for (int i = 0; i < 100_000; i++) checkInteger(random.nextLong());
        assertEquals("-2147483648", ToChars.toChars(Integer.MIN_VALUE));
    }

    private static void checkInteger(long value) {
        assertEquals(Long.toString(value), ToChars.toChars(value));
        char[] buffer = new char[21];
        buffer[20] = '!';
        int n = ToChars.writeLong(buffer, value);
        assertEquals(Long.toString(value), new String(buffer, 0, n));
        assertEquals('!', buffer[20]);
        StringBuilder builder = new StringBuilder("prefix:");
        ToChars.appendLong(builder, value);
        assertEquals("prefix:" + value, builder.toString());
    }

    // The C++ digit generator, originally a Dragonbox port, was replaced with a
    // port of Zmij claiming byte-identical output; append_double_formatting pins
    // its exact text at every layout boundary, subnormals, extreme exponents, signed
    // zero and the 2^53 integer limit. This backend emits Java-canonical notation
    // rather than printf("%g") style, so every case is pinned twice over: the exact
    // JVM text, and the proof that the upstream C++ text denotes the identical double
    // (all 34 cases agree in their shortest round-trip digits modulo that documented
    // notation deviation). The single exception is Double.MIN_VALUE: upstream prints
    // "5e-324", while Java's one-digit/two-digit disambiguation canonicalizes it to
    // "4.9E-324" — both round-trip to the same bits.
    // Mirrors C++ append_double_formatting.
    @Test void upstreamAppendDoubleFormattingCases() {
        String[][] cases = {
            {"0.0", "0.0", "0.0"},
            {"-0.0", "-0.0", "-0.0"},
            {"1.0", "1.0", "1.0"},
            {"-1.5", "-1.5", "-1.5"},
            {"0.1", "0.1", "0.1"},
            {"0.3", "0.3", "0.3"},
            {"0.5", "0.5", "0.5"},
            {"4.35", "4.35", "4.35"},
            {"40.1", "40.1", "40.1"},
            {"100.0", "100.0", "100.0"},
            {"-123.456", "-123.456", "-123.456"},
            {"0.3333333333333333", "0.3333333333333333", "0.3333333333333333"},
            {"123456789.0", "123456789.0", "1.23456789E8"},
            {"1e14", "100000000000000.0", "1.0E14"},
            {"123456789012345.6", "123456789012345.6", "1.234567890123456E14"},
            {"999999999999999.9", "999999999999999.9", "9.999999999999999E14"},
            {"1e15", "1e+15", "1.0E15"},
            {"1.5e15", "1.5e+15", "1.5E15"},
            {"9007199254740993.0", "9.007199254740992e+15", "9.007199254740992E15"},
            {"1e16", "1e+16", "1.0E16"},
            {"1e21", "1e+21", "1.0E21"},
            {"1e23", "1e+23", "1.0E23"},
            {"0.001", "0.001", "0.001"},
            {"0.0001", "0.0001", "1.0E-4"},
            {"0.00012345", "0.00012345", "1.2345E-4"},
            {"1e-5", "1e-05", "1.0E-5"},
            {"1.5e-7", "1.5e-07", "1.5E-7"},
            {"1e100", "1e+100", "1.0E100"},
            {"1e-100", "1e-100", "1.0E-100"},
            {"1.2345678901234567e-300", "1.2345678901234568e-300", "1.2345678901234568E-300"},
            {"2.2250738585072014e-308", "2.2250738585072014e-308", "2.2250738585072014E-308"},
            {"2.225073858507201e-308", "2.225073858507201e-308", "2.225073858507201E-308"},
            {"5e-324", "5e-324", "4.9E-324"},
            {"1.7976931348623157e308", "1.7976931348623157e+308", "1.7976931348623157E308"},
        };
        // Upstream evaluates the twelfth row as the expression {@code 1.0 / 3.0}; the literal
        // above is that quotient's shortest spelling, which parses back to identical bits, so the
        // table needs no arithmetic cells and no special case for them.
        for (String[] c : cases) {
            double value = Double.parseDouble(c[0]);
            long bits = Double.doubleToRawLongBits(value);

            String emitted = ToChars.toChars(value);
            assertEquals(c[2], emitted, c[0]);
            // Fixture self-check: both spellings really do denote this double, whichever notation.
            assertEquals(bits, Double.doubleToRawLongBits(Double.parseDouble(c[1])), c[0]);
            assertEquals(bits, Double.doubleToRawLongBits(Double.parseDouble(c[2])), c[0]);

            // Same shortest significant digits, modulo the exponent notation deviation -- except
            // where Java deliberately widens a lone digit, keyed on the value, not on a label.
            boolean sameDigits = new BigDecimal(c[2]).stripTrailingZeros()
                    .compareTo(new BigDecimal(c[1]).stripTrailingZeros()) == 0;
            if (value == Double.MIN_VALUE) {
                assertFalse(sameDigits, "Java resolves MIN_VALUE to two digits, C++ to one");
            } else {
                assertTrue(sameDigits, c[0] + ": cpp=" + c[1] + " jvm=" + c[2]);
            }

            // Parity for the entry points production actually uses: the fractured writer appends,
            // the analyzer sizes. Pinning only toChars() would let those drift while this stayed green.
            StringBuilder out = new StringBuilder();
            ToChars.appendTo(out, value);
            assertEquals(emitted, out.toString(), c[0] + ": appendTo");
            assertEquals(emitted.length(), ToChars.canonicalLength(value), c[0] + ": canonicalLength");

            ToChars.Scratch scratch = ToChars.scratch();                 // the reused-buffer routes
            StringBuilder reused = new StringBuilder();
            ToChars.appendTo(reused, value, scratch);
            assertEquals(emitted, reused.toString(), c[0] + ": appendTo(Scratch)");
            assertEquals(emitted.length(), ToChars.canonicalLength(value, scratch),
                    c[0] + ": canonicalLength(Scratch)");
        }

        // The non-finite spellings size without rendering; the analyzer depends on these.
        assertEquals(3, ToChars.canonicalLength(Double.NaN));
        assertEquals(8, ToChars.canonicalLength(Double.POSITIVE_INFINITY));
        assertEquals(9, ToChars.canonicalLength(Double.NEGATIVE_INFINITY));
    }

    @Test void specialValuesAndNotationBoundaries() {
        for (double value : new double[]{0.0, -0.0, Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, Double.MIN_VALUE, Double.MIN_NORMAL, Double.MAX_VALUE,
                1e-3, 1e-4, 1e6, 1e7, 1e23, 1e-323, 2e-323, 1.2345678901234567,
                0x1p63, 0x1p53, 0x1p-25, 0x1p-24}) {
            check(value);
            fallback(value);
            if (Double.isFinite(value) && value != 0) {
                check(-value);
                check(Math.nextDown(value));
                check(Math.nextUp(value));
            }
        }
        assertEquals("4.9E-324", ToChars.toChars(Double.MIN_VALUE));
        assertFalse(ToChars.fastPath(Double.POSITIVE_INFINITY));
        assertFalse(ToChars.fastPath(0x1p63));
        assertTrue(ToChars.fastPath(1234));
    }

    @Test void everyBinaryExponentAndAdjacentValues() {
        for (int exponent = -1074; exponent <= 1023; exponent++) {
            double value = Math.scalb(1.0, exponent);
            check(value);
            check(Math.nextDown(value));
            check(Math.nextUp(value));
            check(-value);
            fallback(value);
        }
    }

    @Test void decimalPowersAndNeighbors() {
        for (int exponent = -323; exponent <= 308; exponent++) {
            double value = Double.parseDouble("1e" + exponent);
            check(value);
            check(Math.nextDown(value));
            check(Math.nextUp(value));
            fallback(value);
        }
    }

    @Test void randomBitPatternsMatchJava() {
        Random random = new Random(0xD12A60B0L);
        for (int i = 0; i < 1_000_000; i++) check(Double.longBitsToDouble(random.nextLong()));
    }

    @Test void subnormalsAndIndependentFallback() {
        Random random = new Random(0xFA11BAC);
        for (long bits = 1; bits <= 1000; bits++) {
            check(Double.longBitsToDouble(bits));
            fallback(Double.longBitsToDouble(bits));
        }
        for (int i = 0; i < 5000; i++) {
            double value = Double.longBitsToDouble(random.nextLong());
            fallback(value);
            check(Double.longBitsToDouble(random.nextLong() & ((1L << 52) - 1)));
        }
    }

    /**
     * Mirrors dtoa_impl::pow10_significands: 128-bit significands of 10^k, k in [-293, 323],
     * normalized into [2^127, 2^128) and rounded DOWN. Upstream Dragonbox cached the same
     * powers rounded up, so this pin is what tells the two generators apart.
     */
    @Test void powerTableHoldsFloorRounded128BitSignificands() {
        assertEquals(617 * 2, ZmijCache.POW10_SIGNIFICANDS.length);
        for (int k = -293; k <= 323; k++) {
            BigInteger numerator = k >= 0 ? BigInteger.TEN.pow(k) : BigInteger.ONE;
            BigInteger denominator = k >= 0 ? BigInteger.ONE : BigInteger.TEN.pow(-k);
            int binaryExponent = floorLog2(numerator, denominator);
            int shift = 127 - binaryExponent;
            BigInteger expected = shift >= 0
                    ? numerator.shiftLeft(shift).divide(denominator)
                    : numerator.divide(denominator.shiftLeft(-shift));
            int index = 2 * (k + 293); // dtoa_impl::pow10_min_k is -293
            long high = ZmijCache.POW10_SIGNIFICANDS[index];
            long low = ZmijCache.POW10_SIGNIFICANDS[index + 1];
            assertTrue(high < 0, "significand of 10^" + k + " is not normalized");
            BigInteger stored = new BigInteger(Long.toUnsignedString(high)).shiftLeft(64)
                    .or(new BigInteger(Long.toUnsignedString(low)));
            assertEquals(0, expected.compareTo(stored), "10^" + k + " is not rounded down");
            assertTrue(expected.compareTo(stored.add(BigInteger.ONE)) < 0,
                    "10^" + k + " is more than one limb ulp below the exact value");
        }
    }

    /** floor(log2(numerator / denominator)) for positive BigIntegers. */
    private static int floorLog2(BigInteger numerator, BigInteger denominator) {
        int exponent = numerator.bitLength() - denominator.bitLength();
        boolean atLeast = exponent >= 0
                ? numerator.compareTo(denominator.shiftLeft(exponent)) >= 0
                : numerator.shiftLeft(-exponent).compareTo(denominator) >= 0;
        return atLeast ? exponent : exponent - 1;
    }

    /**
     * dtoa_impl::digit_offsets turns the fractional part of the 128-bit product into the
     * extra (17th) digit: {@code (fractional + DIGIT_OFFSETS[fractional >>> 60]) >>> 60}
     * must be the nearest integer to fractional · 10 / 2^64, ties to even (Zmij.lean upstream).
     */
    @Test void digitOffsetsRoundTheExtraDigitToNearestTiesEven() {
        assertEquals(16, ZmijCache.DIGIT_OFFSETS.length);
        BigInteger modulus = BigInteger.ONE.shiftLeft(64);
        List<Long> samples = new ArrayList<>();
        for (int d = 0; d <= 9; d++) { // the exact ties d/10 · 2^64 and their neighbours
            long center = modulus.multiply(BigInteger.valueOf(d)).divide(BigInteger.TEN).longValue();
            for (int delta = -6; delta <= 6; delta++) samples.add(center + delta);
        }
        for (int cell = 0; cell < 16; cell++) {
            samples.add((long) cell << 60);
            samples.add(((long) cell << 60) - 1);
        }
        samples.add(0L);
        samples.add(-1L); // 2^64 - 1
        Random random = new Random(0x2DE1_1FEE7L);
        for (int cell = 0; cell < 16; cell++) {
            for (int i = 0; i < 20_000; i++) {
                samples.add(((long) cell << 60) | random.nextLong() >>> 4);
            }
        }
        for (long fractional : samples) {
            int cell = (int) (fractional >>> 60);
            int actual = (int) ((fractional + ZmijCache.DIGIT_OFFSETS[cell]) >>> 60);
            BigInteger[] quotientAndRemainder =
                    new BigInteger(Long.toUnsignedString(fractional)).multiply(BigInteger.TEN)
                            .divideAndRemainder(modulus);
            int expected = quotientAndRemainder[0].intValue();
            int doubled = quotientAndRemainder[1].shiftLeft(1).compareTo(modulus);
            if (doubled > 0 || (doubled == 0 && (expected & 1) != 0)) expected++;
            assertEquals(expected, actual, () -> "fractional=" + Long.toHexString(fractional));
            // A fractional part that rounds up past the candidate carries into digit 10.
            assertTrue(actual >= 0 && actual <= 10, "not a decimal digit or a carry: " + actual);
        }
    }

    /**
     * The cached-power index of dtoa_impl::to_decimal stays inside the table for every raw
     * binary64 exponent, in both the regular and the powers-of-two branch. bin_exp runs from
     * 1 - exp_offset (a subnormal) through 2046 - exp_offset (the largest finite exponent).
     */
    @Test void powerTableCoversEveryBinary64Exponent() {
        for (int binaryExponent = 1 - 1075; binaryExponent <= 2046 - 1075; binaryExponent++) {
            for (boolean regular : new boolean[]{true, false}) {
                int decimalExponent = Zmij.computeDecExp(binaryExponent, regular);
                int index = 2 * (-decimalExponent - 1 + 293); // dtoa_impl::pow10_min_k is -293
                assertTrue(index >= 0 && index + 1 < ZmijCache.POW10_SIGNIFICANDS.length,
                        "no cached power for bin_exp=" + binaryExponent + " regular=" + regular);
            }
        }
    }

    /**
     * The corpora simdjson used to qualify the Zmij port: every binary exponent with dense
     * and random significands, the subnormals, short decimals and integers, powers of two and
     * ten at ±3 ulp, and random bit patterns. Every one of them must agree with the canonical
     * Java text this backend targets, digit for digit.
     */
    @Test void zmijDigitsMatchTheCanonicalTextAcrossTheUpstreamCorpora() {
        Random random = new Random(0xC0FFEE12345L);
        for (long i = 1; i <= 500_000; i++) {
            check(i / 100.0);          // prices: at most 8 significant digits
            check((double) i);         // integers stored as doubles
        }
        for (long bits = 1; bits <= 200_000; bits++) check(Double.longBitsToDouble(bits)); // subnormals
        for (int exponent = -1022; exponent <= 1023; exponent++) {
            long biased = (long) (exponent + 1023) << 52;
            for (int i = 0; i < 32; i++) { // dense and random significands per binary exponent
                check(Double.longBitsToDouble(biased | random.nextLong() & ((1L << 52) - 1)));
            }
        }
        for (int exponent = -1074; exponent <= 1023; exponent++) { // powers of two at ±3 ulp
            double value = Math.scalb(1.0, exponent);
            check(value);
            double up = value;
            double down = value;
            for (int ulp = 1; ulp <= 3; ulp++) {
                up = Math.nextUp(up);
                down = Math.nextDown(down);
                check(up);
                check(down);
                check(-up);
                check(-down);
            }
        }
        for (int exponent = -323; exponent <= 308; exponent++) { // powers of ten at ±3 ulp
            double value = Double.parseDouble("1e" + exponent);
            double up = value;
            double down = value;
            for (int ulp = 0; ulp <= 3; ulp++) {
                check(up);
                check(down);
                up = Math.nextUp(up);
                down = Math.nextDown(down);
            }
        }
        for (int i = 0; i < 1_000_000; i++) { // random bit patterns, finite ones only
            double value = Double.longBitsToDouble(random.nextLong());
            if (Double.isFinite(value)) check(value);
        }
    }

    /**
     * {@link ToChars#canonicalLength(double)} is the allocation-free width used to size aligned
     * columns; it has to agree with the text the writer emits, everywhere.
     */
    @Test void canonicalLengthMatchesEmittedText() {
        double[] fixed = {
                0.0, -0.0, 1.0, -1.0, 0.1, 0.3, 4.35, 40.1, 100.0, -123.456, 1.0 / 3.0,
                123456789.0, 1e14, 123456789012345.6, 999999999999999.9, 1e15, 1.5e15, 1e16,
                1e21, 1e23, 0.001, 0.0001, 0.00012345, 1e-5, 1.5e-7, 1e100, 1e-100,
                1.2345678901234567e-300, 2.2250738585072014e-308, 2.225073858507201e-308,
                Double.MIN_VALUE, -Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE,
                Double.MIN_NORMAL, 9007199254740993.0, 9999999.9375, 123456.789, 1e-323,
                Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        };
        for (double v : fixed) {
            assertEquals(String.valueOf(v).length(), ToChars.canonicalLength(v), () -> String.valueOf(v));
        }

        // Every binary exponent with dense and random significands, plus neighbors and signs.
        Random r = new Random(4242);
        for (int e = -1074; e <= 1023; e++) {
            double base = Math.scalb(1.0, e);
            for (int u = -3; u <= 3; u++) {
                double v = base;
                for (int s = 0; s < Math.abs(u); s++) {
                    v = u < 0 ? Math.nextDown(v) : Math.nextUp(v);
                }
                assertEquals(String.valueOf(v).length(), ToChars.canonicalLength(v));
                assertEquals(String.valueOf(-v).length(), ToChars.canonicalLength(-v));
            }
            for (int j = 0; j < 8; j++) {
                double v = Math.scalb(1.0 + (r.nextLong() & 0xffffff) / 16777216.0, e);
                assertEquals(String.valueOf(v).length(), ToChars.canonicalLength(v), () -> String.valueOf(v));
                assertEquals(String.valueOf(-v).length(), ToChars.canonicalLength(-v));
            }
        }
        for (int exp = -323; exp <= 308; exp++) {
            double v = Double.parseDouble("1e" + exp);
            for (int u = 0; u <= 3; u++) {
                assertEquals(String.valueOf(v).length(), ToChars.canonicalLength(v));
                assertEquals(String.valueOf(-v).length(), ToChars.canonicalLength(-v));
                v = Math.nextUp(v);
            }
        }
        // Short decimals -- the shape real documents show, where notation branches crowd each other.
        for (long cents = 1; cents <= 2_000_000; cents++) {
            double v = cents / 100.0;
            assertEquals(String.valueOf(v).length(), ToChars.canonicalLength(v), () -> String.valueOf(v));
        }
        for (int i = 0; i < 500_000; i++) {
            long bits = r.nextLong();
            double v = Double.longBitsToDouble(bits);
            assertEquals(String.valueOf(v).length(), ToChars.canonicalLength(v), () -> String.valueOf(v));
        }
    }

    @Test void grisuExponentEstimateMatchesExactBinaryPowers() {
        for (int e = -1074; e <= 1023; e++) {
            BigDecimal exact = new BigDecimal(Math.scalb(1.0, e));
            int expected = exact.precision() - exact.scale() - 1;
            assertEquals(expected, ToChars.grisuExponent(e), "e=" + e);
        }
        assertThrows(IllegalArgumentException.class, () -> ToChars.grisuExponent(-1075));
        assertThrows(IllegalArgumentException.class, () -> ToChars.grisuExponent(1024));
    }
}
