package org.simdjson.internal;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/** Slow, independent nearest/shortest decimal search using exact binary64 arithmetic. */
final class ExactDoubleDecimal {
    private ExactDoubleDecimal() {}


    /**
     * The same exact search, folding into {@code out} as significand and exponent instead of a
     * result object, so a caller sizing or writing many numbers allocates nothing at this seam.
     * Input is finite, positive and nonzero.
     */
    static void generate(double value, long[] out) {
        // This constructor expands the exact binary value, unlike valueOf(double),
        // which would secretly call Double.toString.
        BigDecimal exact = new BigDecimal(value);
        int binaryExponent = Math.getExponent(value);
        if (binaryExponent == Double.MIN_EXPONENT - 1) {
            long fraction = Double.doubleToRawLongBits(value);
            binaryExponent = 63 - Long.numberOfLeadingZeros(fraction) - 1074;
        }
        int decimalExponent = ToChars.grisuExponent(binaryExponent);
        // The fixed-point estimate is at most one below the true decimal order.
        if (exact.compareTo(BigDecimal.ONE.scaleByPowerOfTen(decimalExponent + 1)) >= 0) {
            decimalExponent++;
        }
        // Java's selection considers precision 1 AND 2 when the shortest has
        // one digit. Searching from 2 implements that rule directly.
        for (int precision = 2; precision <= 17; precision++) {
            int scale = precision - 1 - decimalExponent;
            BigDecimal nearest = exact.setScale(scale, RoundingMode.HALF_EVEN);
            BigDecimal unit = BigDecimal.ONE.scaleByPowerOfTen(-scale);
            BigDecimal best = null;
            BigDecimal distance = null;
            // At powers of two the round-trip interval is asymmetric. If the
            // nearest grid point is outside, a neighboring one may still fit.
            for (int offset = -1; offset <= 1; offset++) {
                BigDecimal candidate = nearest.add(unit.multiply(BigDecimal.valueOf(offset)));
                if (candidate.signum() <= 0 || candidate.doubleValue() != value) continue;
                BigDecimal d = candidate.subtract(exact).abs();
                if (best == null || d.compareTo(distance) < 0
                        || (d.compareTo(distance) == 0 && !candidate.unscaledValue().testBit(0))) {
                    best = candidate;
                    distance = d;
                }
            }
            if (best != null) {
                best = best.stripTrailingZeros();
                BigInteger significand = best.unscaledValue();
                out[0] = significand.longValueExact();
                out[1] = -best.scale();
                return;
            }
        }
        throw new AssertionError("Binary64 requires at most 17 significant decimal digits");
    }
}
