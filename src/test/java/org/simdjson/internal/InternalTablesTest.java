package org.simdjson.internal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies the Java ports of the {@code simdjson::internal} lookup tables match the C++ sources
 * ({@code src/internal/jsoncharutils_tables.cpp} and {@code src/internal/simdprune_tables.cpp}).
 *
 * <p>The tables are validated against representative values taken directly from the C++ array
 * initializers. A mismatch indicates a transcription error in the 1:1 port.
 */
class InternalTablesTest {

    @Test
    void structuralOrWhitespaceNegatedMatchesCpp() {
        boolean[] t = JsonCharUtilsTables.structural_or_whitespace_negated;
        assertEquals(256, t.length);
        // Space 0x20, linefeed 0x0a, tab 0x09, CR 0x0d are whitespace -> table false (negated).
        assertEquals(false, t[' ' & 0xff]);
        assertEquals(false, t['\t' & 0xff]);
        assertEquals(false, t['\n' & 0xff]);
        assertEquals(false, t['\r' & 0xff]);
        // '{' 0x7b, '}' 0x7d, ':' 0x3a, '[' 0x5b, ']' 0x5d, ',' 0x2c are structural -> false.
        assertEquals(false, t['{' & 0xff]);
        assertEquals(false, t['}' & 0xff]);
        assertEquals(false, t[':' & 0xff]);
        assertEquals(false, t['[' & 0xff]);
        assertEquals(false, t[']' & 0xff]);
        assertEquals(false, t[',' & 0xff]);
        // NUL is treated as not-structural/not-whitespace in the actual table (value 1),
        // even though the C++ header comment lists NULL as a structural character.
        assertEquals(true, t[0]);
        // A normal letter is not structural/whitespace -> true.
        assertEquals(true, t['a' & 0xff]);
        assertEquals(true, t[0xff]);
    }

    @Test
    void structuralOrWhitespaceMatchesCpp() {
        boolean[] t = JsonCharUtilsTables.structural_or_whitespace;
        assertEquals(256, t.length);
        assertEquals(true, t[' ' & 0xff]);
        assertEquals(true, t['\t' & 0xff]);
        assertEquals(true, t['\n' & 0xff]);
        assertEquals(true, t['\r' & 0xff]);
        assertEquals(true, t['{' & 0xff]);
        assertEquals(true, t['}' & 0xff]);
        assertEquals(true, t[':' & 0xff]);
        assertEquals(true, t['[' & 0xff]);
        assertEquals(true, t[']' & 0xff]);
        assertEquals(true, t[',' & 0xff]);
        assertEquals(false, t['a' & 0xff]);
    }

    @Test
    void digitToVal32MatchesCppOffsets() {
        int[] t = JsonCharUtilsTables.digit_to_val32;
        assertEquals(886, t.length);
        // Unit zone (offset 0): '0'..'9' map to 0..9; remainder 0xFFFFFFFF.
        assertEquals(-1, t[0]);
        for (int d = 0; d < 10; d++) {
            assertEquals(d, t['0' + d]); // '0' = 0x30 = 48
        }
        assertEquals(-1, t[0x3a]); // ':' is not a digit -> 0xFFFFFFFF
        assertEquals(-1, t[10]);
        // Hex 'A'..'F' (0x41..0x46) in the +420 zone map to 0xa00..0xf00.
        for (int k = 0; k < 6; k++) {
            assertEquals(0xa00 + k * 0x100, t[420 + 'A' + k]);
        }
        // Lowercase 'a'..'f' (0x61..) in the +420 zone map to 0xa00..0xf00.
        for (int k = 0; k < 6; k++) {
            assertEquals(0xa00 + k * 0x100, t[420 + 'a' + k]);
        }
        // Highest zone (+630): '0'..'9' map to 0..0x9000.
        for (int d = 0; d < 10; d++) {
            assertEquals(d * 0x1000, t[630 + '0' + d]);
        }
    }

    @Test
    void bitsSetTable256Mul2MatchesCpp() {
        int[] t = SimdPruneTables.BitsSetTable256mul2;
        assertEquals(256, t.length);
        assertEquals(0, t[0]);
        assertEquals(2, t[1]);
        assertEquals(16, t[0xff]);
        // Popcount(0x0f) * 2 = 8.
        assertEquals(8, t[0x0f]);
    }

    @Test
    void pshufbCombineTableMatchesCpp() {
        int[] t = SimdPruneTables.pshufb_combine_table;
        assertEquals(272, t.length);
        // First 16 bytes are identity 0..15.
        for (int i = 0; i < 16; i++) {
            assertEquals(i, t[i]);
        }
        // Second block (indices 16..31) drops byte 0x07: 00 01 02 03 04 05 06 08 .. 0f ff.
        assertEquals(0x00, t[16]);
        assertEquals(0x01, t[17]);
        assertEquals(0x08, t[23]);
        assertEquals(0x09, t[24]);
        assertEquals(0x0f, t[30]);
        assertEquals(0xff, t[31]);
        // Trailing (implicitly zero-filled in C++) entries are 0.
        for (int i = 272 - 8; i < 272; i++) {
            assertEquals(0, t[i]);
        }
    }

    @Test
    void thintableEpi8MatchesCpp() {
        long[] t = SimdPruneTables.thintable_epi8;
        assertEquals(256, t.length);
        // The C++ thintable_epi8 values are uint64 bit patterns.
        // [0] = 0x0706050403020100 (identity, no compression).
        assertEquals(0x0706050403020100L, t[0]);
        // [1] = 0x0007060504030201 (one nibble removed from the bottom).
        assertEquals(0x0007060504030201L, t[1]);
        // [255] = 0x0000000000000000 (all compressed away).
        assertEquals(0x0000000000000000L, t[255]);
    }
}