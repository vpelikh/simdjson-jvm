package org.simdjson;

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Port of {@code c++/tests/unicode_tests.cpp}: the hard-coded Autobahn/WebSocket UTF-8 vectors,
 * the "puzzler" regression input and the brute-force SIMD-vs-scalar comparison.
 *
 * <p>The scalar reference validator is imported from {@code FuzzTargets.referenceValidateUtf8}
 * (the same {@code basic_validate_utf8} helper the C++ test uses).
 */
class UnicodeTest {

    private static boolean validateBytes(byte[] bytes) {
        return Simdjson.validateUtf8(MemorySegment.ofArray(bytes), bytes.length);
    }

    // -------------------------------------------------------------- hard-coded

    @Test
    void validSequences() {
        byte[][] good = {
                {0x61},                                     // "a"
                {(byte) 0xC3, (byte) 0xB1},                 // ñ
                {(byte) 0xE2, (byte) 0x82, (byte) 0xA1},    // ₡
                {(byte) 0xF0, (byte) 0x90, (byte) 0x8C, (byte) 0xBC}, // 𐌼
                {(byte) 0xC2, (byte) 0x80},                 // 6.7.2
                {(byte) 0xF0, (byte) 0x90, (byte) 0x80, (byte) 0x80}, // 6.7.4
                {(byte) 0xEE, (byte) 0x80, (byte) 0x80},    // 6.11.2
                {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},    // BOM
        };
        for (byte[] bytes : good) {
            assertTrue(validateBytes(bytes), () -> "expected valid UTF-8: " + hex(bytes));
        }
    }

    @Test
    void invalidSequences() {
        byte[][] bad = {
                {(byte) 0xC3, 0x28},                                  // 0
                {(byte) 0xA0, (byte) 0xA1},                           // 1
                {(byte) 0xE2, 0x28, (byte) 0xA1},                     // 2
                {(byte) 0xE2, (byte) 0x82, 0x28},                     // 3
                {(byte) 0xF0, 0x28, (byte) 0x8C, (byte) 0xBC},        // 4
                {(byte) 0xF0, (byte) 0x90, 0x28, (byte) 0xBC},        // 5
                {(byte) 0xF0, 0x28, (byte) 0x8C, 0x28},               // 6
                {(byte) 0xC0, (byte) 0x9F},                           // 7 (overlong)
                {(byte) 0xF5, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF}, // 8
                {(byte) 0xED, (byte) 0xA0, (byte) 0x81},              // 9 (surrogate)
                {(byte) 0xF8, (byte) 0x90, (byte) 0x80, (byte) 0x80, (byte) 0x80}, // 10
                // "123456789012345" + an incomplete lead byte
                concat("123456789012345".getBytes(StandardCharsets.US_ASCII), (byte) 0xED),
                concat("123456789012345".getBytes(StandardCharsets.US_ASCII), (byte) 0xF1),
                concat("123456789012345".getBytes(StandardCharsets.US_ASCII), (byte) 0xC2),
                {(byte) 0xC2, 0x7F},                                  // 14
                {(byte) 0xCE},                                        // 6.6.1
                {(byte) 0xCE, (byte) 0xBA, (byte) 0xE1},              // 6.6.3
                {(byte) 0xCE, (byte) 0xBA, (byte) 0xE1, (byte) 0xBD}, // 6.6.4
                {(byte) 0xCE, (byte) 0xBA, (byte) 0xE1, (byte) 0xBD, (byte) 0xB9, (byte) 0xCF}, // 6.6.6
                {(byte) 0xCE, (byte) 0xBA, (byte) 0xE1, (byte) 0xBD, (byte) 0xB9,
                        (byte) 0xCF, (byte) 0x83, (byte) 0xCE},      // 6.6.8
                {(byte) 0xDF},                                        // 6.14.6
                {(byte) 0xEF, (byte) 0xBF},                           // 6.14.7
                {(byte) 0x80},
                {(byte) 0x91, (byte) 0x85, (byte) 0x95, (byte) 0x9E},
                {0x6C, 0x02, (byte) 0x8E, 0x18},
        };
        for (byte[] bytes : bad) {
            assertFalse(validateBytes(bytes), () -> "expected invalid UTF-8: " + hex(bytes));
        }
    }

    /**
     * The "puzzler" input from {@code unicode_tests.cpp}: a 64-byte buffer that historically
     * fooled the lookup-based validator into accepting invalid input. It must be rejected.
     */
    @Test
    void puzzlerBad64IsRejected() {
        byte[] bad64 = new byte[64];
        bad64[13] = 0x1C;
        bad64[30] = (byte) 0x80;
        assertFalse(validateBytes(bad64), () -> "puzzler input must be invalid: " + hex(bad64));
    }

    // ------------------------------------------------------------- brute force

    @Test
    void simdAgreesWithScalarReferenceOnRandomUtf8() {
        Random random = new Random(0xC0FFEEL);
        for (int i = 0; i < 200; i++) {
            byte[] utf8 = randomUtf8(random, random.nextInt(256));
            assertTrue(validateBytes(utf8), "generated UTF-8 must be valid");
            for (int flip = 0; flip < 40; flip++) {
                byte[] mutated = utf8.clone();
                if (mutated.length > 0) {
                    mutated[random.nextInt(mutated.length)] = (byte) random.nextInt(256);
                }
                boolean simd = validateBytes(mutated);
                boolean reference = org.simdjson.fuzz.FuzzTargets.referenceValidateUtf8(mutated);
                assertTrue(simd == reference,
                        () -> "SIMD/scalar UTF-8 disagreement on " + hex(mutated)
                                + " (simd=" + simd + ", reference=" + reference + ")");
            }
        }
    }

    /**
     * Generate valid UTF-8 bytes, mirroring {@code RandomUTF8} from the C++ test: a random mix of
     * 1-, 2-, 3- and 4-byte sequences with the correct range constraints per lead byte.
     */
    private static byte[] randomUtf8(Random random, int outputBytes) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        while (out.size() < outputBytes) {
            int kind = random.nextInt(4);
            switch (kind) {
                case 0 -> out.write(random.nextInt(0x7F) + 1); // 1..0x7F, never NUL
                case 1 -> {
                    int lead;
                    do {
                        lead = 0xC0 | random.nextInt(0x20);
                    } while (lead < 0xC2);
                    out.write(lead);
                    out.write(0x80 | random.nextInt(0x40));
                }
                case 2 -> {
                    int lead = 0xE0 | random.nextInt(0x10);
                    int second = 0x80 | random.nextInt(0x40);
                    if (lead == 0xE0) {
                        while (second < 0xA0) {
                            second = 0x80 | random.nextInt(0x40);
                        }
                    } else if (lead == 0xED) {
                        while (second > 0x9F) {
                            second = 0x80 | random.nextInt(0x40);
                        }
                    }
                    out.write(lead);
                    out.write(second);
                    out.write(0x80 | random.nextInt(0x40));
                }
                default -> {
                    int lead = 0xF0 | random.nextInt(0x08);
                    while (lead > 0xF4) {
                        lead = 0xF0 | random.nextInt(0x08);
                    }
                    int second = 0x80 | random.nextInt(0x40);
                    if (lead == 0xF0) {
                        while (second < 0x90) {
                            second = 0x80 | random.nextInt(0x40);
                        }
                    } else if (lead == 0xF4) {
                        while (second > 0x8F) {
                            second = 0x80 | random.nextInt(0x40);
                        }
                    }
                    out.write(lead);
                    out.write(second);
                    out.write(0x80 | random.nextInt(0x40));
                    out.write(0x80 | random.nextInt(0x40));
                }
            }
        }
        return out.toByteArray();
    }

    private static byte[] concat(byte[] prefix, byte suffix) {
        byte[] out = new byte[prefix.length + 1];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        out[prefix.length] = suffix;
        return out;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}