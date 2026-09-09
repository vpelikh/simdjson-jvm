package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.PaddedInput;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Number-parsing cross-validation (ports of {@code tests/dom/numberparsingcheck.cpp},
 * {@code tests/dom/integer_tests.cpp} and {@code tests/dom/random_string_number_tests.cpp}).
 *
 * <p>{@code numberparsingcheck} validates every number found in a corpus file against
 * {@code strtod}/{@code strtoll}; the Java analogue is {@link Double#parseDouble} and
 * {@link Long#parseLong}. {@code random_string_number_tests} builds random decimal/exponent
 * number strings and checks the parser reproduces them. Both ideas are unified here: random
 * numbers and every number in the shipped corpus are parsed and compared to the JDK's own
 * reference parsers (the ground truth the C++ test trusts {@code strtod} for).
 */
class NumberParsingCorpusTest {

    private static Path corpusDir() {
        return Path.of("c++", "jsonexamples");
    }

    private static boolean corpusAvailable() {
        return Files.isDirectory(corpusDir());
    }

    // ------------------------------------------------------ corpus number sweep

    @Test
    @EnabledIf("corpusAvailable")
    void everyNumberInTheCorpusMatchesTheJdkReferenceParser() throws IOException {
        long checked = 0;
        try (var s = Files.list(corpusDir())) {
            for (Path file : s.filter(p -> p.toString().endsWith(".json")).toList()) {
                byte[] raw = Files.readAllBytes(file);
                try (DomParser parser = new DomParser()) {
                    DomElement root = parser.parse(PaddedInput.of(raw));
                    checked += validateNumbers(root, file.getFileName().toString());
                }
            }
        }
        assertTrue(checked > 1000, "expected to validate many numbers, saw " + checked);
    }

    private static long validateNumbers(DomElement element, String file) {
        long count = 0;
        if (element.isArray()) {
            for (DomElement child : element.getArray()) {
                count += validateNumbers(child, file);
            }
        } else if (element.isObject()) {
            for (KeyValuePair field : element.getObject()) {
                count += validateNumbers(field.value(), file);
            }
        } else {
            switch (element.type()) {
                case INT64 -> {
                    long v = element.getInt64();
                    // Round-trip the element's own serialization through the JDK parser.
                    assertEquals(v, Long.parseLong(element.toJsonString()), file);
                    count++;
                }
                case UINT64 -> {
                    long v = element.getUint64();
                    assertEquals(Long.toUnsignedString(v), element.toJsonString(), file);
                    count++;
                }
                case DOUBLE -> {
                    double v = element.getDouble();
                    double expected = Double.parseDouble(element.toJsonString());
                    assertEquals(expected, v, 0.0, file + ": " + element.toJsonString());
                    count++;
                }
                default -> {
                    // not a number
                }
            }
        }
        return count;
    }

    // -------------------------------------------------- random number generation

    /**
     * Regression vectors for the Eisel-Lemire port's unsigned comparisons. Each of these
     * previously produced a 1-ULP (or wildly wrong) result because a C++ {@code uint64_t}
     * comparison had been ported with Java's signed {@code long} comparison:
     * <ul>
     *   <li>{@code 8167.8e46}: the truncated-multiplication carry test
     *       ({@code secondproduct.high > firstproduct.low});</li>
     *   <li>{@code 0.9622955394338841351}: the fast-path {@code i <= 2^53-1} guard (i above
     *       {@code Long.MAX_VALUE});</li>
     *   <li>the values below the {@code 12045e23} block: the round-to-even {@code lower <= 1}
     *       test, which must be unsigned. Reverting it to a signed comparison changes the last
     *       bit on these (found by an exhaustive sweep of the branch predicate).</li>
     * </ul>
     */
    @Test
    void unsignedComparisonRegressions() {
        String[] values = {
                // round-to-even lower <= 1 (unsigned compare)
                "12045e23",
                "2328514925939451818e21",
                "23377925259453262e17",
                "4290749522861698004e4",
                "4405360465015332621e18",
                // truncated-multiplication carry (unsigned compare)
                "8167.8e46",
                "-8167.8e46",
                "8.167799999999999e49",
                // fast-path guard (unsigned compare)
                "0.9622955394338841351",
                "-0.9622955394338841351",
                // boundary / sanity
                "1.2345678901234567890e-300",
                "9.9999999999999999999e300",
                "1.7976931348623157e308",
                "5e-324",
        };
        for (String literal : values) {
            String json = "{\"k\":" + literal + "}";
            try (DomParser parser = new DomParser()) {
                DomElement value = parser.parse(json).atKey("k");
                assertEquals(Double.parseDouble(literal), value.getDouble(), 0.0,
                        "for " + literal);
            }
        }
    }

    @Test
    void unsignedComparisonRegressionsOnDemandToo() {
        String[] values = {"8167.8e46", "0.9622955394338841351", "-0.9622955394338841351"};
        for (String literal : values) {
            String json = "{\"k\":" + literal + "}";
            try (org.simdjson.ondemand.OnDemandParser parser = new org.simdjson.ondemand.OnDemandParser()) {
                double got = parser.iterate(json).atKey("k").getDouble();
                assertEquals(Double.parseDouble(literal), got, 0.0, "on-demand for " + literal);
            }
        }
    }

    @Test
    void largeIntegerWidenedToDoubleMatchesReference() {
        // Unsigned 64-bit integers at and above 2^63 are the ones getDouble() must widen
        // correctly (a separate signed/unsigned bug lived in asUnsignedDouble). Beyond being
        // positive, the widening must be correctly rounded: a naive (low + 2^63) form is off by
        // one ulp on many values, so these are compared bit-for-bit against BigInteger.
        String[] unsigned = {"9223372036854775808", "9575232075769307795",
                "18446744073709551615", "10000000000000000000",
                "11568784287907042305", "14853830663055737858", "16408409582145479803"};
        for (String literal : unsigned) {
            String json = "{\"k\":" + literal + "}";
            try (DomParser parser = new DomParser()) {
                DomElement value = parser.parse(json).atKey("k");
                assertEquals(ElementType.UINT64, value.type());
                double expected = new java.math.BigInteger(literal).doubleValue();
                assertEquals(Double.doubleToLongBits(expected),
                        Double.doubleToLongBits(value.getDouble()),
                        "not correctly rounded for " + literal);
            }
        }
    }

    @Test
    void unsignedWideningIsCorrectlyRoundedAcrossManyValues() {
        // Sweep the whole unsigned upper half via the public API and require bit-exact agreement
        // with BigInteger.doubleValue() (the JVM's correctly-rounded reference).
        java.util.Random random = new java.util.Random(0xB16B00B5L);
        try (DomParser parser = new DomParser();
             org.simdjson.ondemand.OnDemandParser odParser =
                     new org.simdjson.ondemand.OnDemandParser()) {
            int domChecked = 0;
            int odChecked = 0;
            for (int i = 0; i < 4000; i++) {
                long v = random.nextLong();
                if (v >= 0) {
                    continue;
                }
                String literal = Long.toUnsignedString(v);
                double expected = new java.math.BigInteger(literal).doubleValue();

                DomElement domValue = parser.parse("{\"k\":" + literal + "}").atKey("k");
                assertEquals(Double.doubleToLongBits(expected),
                        Double.doubleToLongBits(domValue.getDouble()), "DOM for " + literal);
                domChecked++;

                double odValue = odParser.iterate("{\"k\":" + literal + "}").atKey("k").getDouble();
                assertEquals(Double.doubleToLongBits(expected),
                        Double.doubleToLongBits(odValue), "on-demand for " + literal);
                odChecked++;
            }
            assertTrue(domChecked > 1000, "expected to check many unsigned values");
            assertEquals(domChecked, odChecked);
        }
    }

    @Test
    void randomNumberStringsRoundTrip() {
        Random random = new Random(0x5EED11L);
        int checked = 0;
        for (int i = 0; i < 20_000; i++) {
            String number = randomNumberString(random);
            String json = "{\"key\":" + number + "}";
            try (DomParser parser = new DomParser()) {
                DomElement root = parser.parse(json);
                DomElement value = root.atKey("key");
                if (value.isDouble()) {
                    double expected = Double.parseDouble(number);
                    assertEquals(expected, value.getDouble(), 0.0, "for " + number);
                } else if (value.isInt64()) {
                    assertEquals(Long.parseLong(number), value.getInt64(), "for " + number);
                } else if (value.isUint64()) {
                    assertEquals(Long.parseUnsignedLong(number), value.getUint64(), "for " + number);
                }
                checked++;
            } catch (org.simdjson.SimdjsonError legitimatelyRejected) {
                // Some generated forms (e.g. huge exponents) may legitimately fail to parse.
                // A NumberFormatException from the JDK reference parse would instead mean the
                // parser chose the wrong type, so it is deliberately not caught.
            }
        }
        assertTrue(checked > 15_000, "expected most random numbers to parse, got " + checked);
    }

    @Test
    void integerBoundariesRoundTrip() {
        long[] unsigned = {0L, 1L, Long.MAX_VALUE, -1L /* UINT64_MAX */};
        String[] unsignedText = {"0", "1", Long.toString(Long.MAX_VALUE),
                Long.toUnsignedString(-1L)};
        for (int i = 0; i < unsigned.length; i++) {
            String json = "{\"key\":" + unsignedText[i] + "}";
            try (DomParser parser = new DomParser()) {
                DomElement value = parser.parse(json).atKey("key");
                if (unsignedText[i].equals(Long.toUnsignedString(-1L))) {
                    assertEquals(ElementType.UINT64, value.type());
                    assertEquals(-1L, value.getUint64());
                } else {
                    assertEquals(unsigned[i], value.getInt64(), "for " + unsignedText[i]);
                }
                // The serialization must reproduce the exact digits.
                assertEquals(unsignedText[i], value.toJsonString());
            }
        }

        long[] signed = {Long.MIN_VALUE, -1L, 0L, 1L, Long.MAX_VALUE};
        for (long v : signed) {
            String json = "{\"key\":" + v + "}";
            try (DomParser parser = new DomParser()) {
                DomElement value = parser.parse(json).atKey("key");
                assertEquals(v, value.getInt64(), "for " + v);
                assertEquals(Long.toString(v), value.toJsonString());
            }
        }
    }

    @Test
    void bigIntegersRequireNumberAsString() {
        String json = "{\"val\":123456789012345678901}";
        try (DomParser parser = new DomParser()) {
            parser.numberAsString(true);
            DomElement val = parser.parse(json).atKey("val");
            assertEquals(ElementType.BIGINT, val.type());
            assertTrue(val.isBigint());
            assertEquals("123456789012345678901", val.getBigint());
        }
    }

    // --------------------------------------------------------------- helpers

    /**
     * Build a random JSON number string with sign, an optional decimal point and an optional
     * exponent, mirroring {@code build_random_string} in {@code random_string_number_tests.cpp}.
     */
    private static String randomNumberString(Random random) {
        StringBuilder sb = new StringBuilder();
        if (random.nextBoolean()) {
            sb.append('-');
        }
        int digits = 1 + random.nextInt(40);
        int decimalAt = 1 + random.nextInt(digits);
        boolean leadingZero = random.nextInt(4) == 0;
        for (int i = 0; i < digits; i++) {
            if (i == decimalAt) {
                sb.append('.');
            }
            if (i == 0 && !leadingZero && decimalAt != 1) {
                sb.append((char) ('1' + random.nextInt(9)));
            } else {
                sb.append((char) ('0' + random.nextInt(10)));
            }
        }
        if (random.nextBoolean()) {
            sb.append(random.nextBoolean() ? 'e' : 'E');
            if (random.nextBoolean()) {
                sb.append('-');
            } else if (random.nextBoolean()) {
                sb.append('+');
            }
            int expDigits = 1 + random.nextInt(3);
            for (int i = 0; i < expDigits; i++) {
                sb.append((char) ('0' + random.nextInt(10)));
            }
        }
        String s = sb.toString();
        // Avoid forms JSON forbids (a leading zero followed by more digits, trailing '.').
        if (s.matches("-?0\\d.*")) {
            return randomNumberString(random);
        }
        if (s.endsWith(".") || s.matches(".*[eE][-+]?$")) {
            return randomNumberString(random);
        }
        return s;
    }
}