package org.simdjson.internal;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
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
            {"1.0 / 3.0", "0.3333333333333333", "0.3333333333333333"},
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
        for (String[] c : cases) {
            double value = c[0].equals("1.0 / 3.0") ? (1.0 / 3.0) : Double.parseDouble(c[0]);
            long bits = Double.doubleToRawLongBits(value);
            assertEquals(c[2], ToChars.toChars(value), c[0]);
            // Both spellings denote exactly this double.
            assertEquals(bits, Double.doubleToRawLongBits(Double.parseDouble(c[2])), c[0]);
            assertEquals(bits, Double.doubleToRawLongBits(Double.parseDouble(c[1])), c[0]);
            // Same shortest significant digits, modulo the exponent notation deviation.
            boolean sameDigits = new BigDecimal(c[2]).stripTrailingZeros()
                    .compareTo(new BigDecimal(c[1]).stripTrailingZeros()) == 0;
            if (c[0].equals("5e-324")) {
                assertFalse(sameDigits, "Java resolves MIN_VALUE to two digits, C++ to one");
            } else {
                assertTrue(sameDigits, c[0] + ": cpp=" + c[1] + " jvm=" + c[2]);
            }
        }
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

    @Test void cachedPowersAreExactRoundedUp128BitValues() {
        assertEquals(619 * 2, DragonboxCache.POWERS.length);
        for (int k = -292; k <= 326; k++) {
            int binaryExponent = Dragonbox.floorLog2Pow10(k);
            BigInteger numerator = BigInteger.TEN.pow(Math.max(k, 0));
            BigInteger denominator = BigInteger.TEN.pow(Math.max(-k, 0));
            int shift = 127 - binaryExponent;
            if (shift >= 0) numerator = numerator.shiftLeft(shift);
            else denominator = denominator.shiftLeft(-shift);
            BigInteger[] qr = numerator.divideAndRemainder(denominator);
            BigInteger expected = qr[0].add(qr[1].signum() == 0 ? BigInteger.ZERO : BigInteger.ONE);
            int index = 2 * (k + 292);
            assertEquals(expected.shiftRight(64).longValue(), DragonboxCache.POWERS[index], "high k=" + k);
            assertEquals(expected.longValue(), DragonboxCache.POWERS[index + 1], "low k=" + k);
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
