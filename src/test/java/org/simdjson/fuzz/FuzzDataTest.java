package org.simdjson.fuzz;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link FuzzData}, the port of the C++ {@code fuzz/FuzzUtils.h} buffer reader.
 *
 * <p>These pin the byte-level contract the fuzz targets rely on: little-endian decoding, the
 * "return 0 / zero-fill when exhausted" totality rule, the {@code getInt} width selection, and the
 * {@code "\n~~\n"} split. Two target bugs were caused by this code (a 4-vs-8-byte read width and a
 * sign-truncation OOM), so the widths and bounds are asserted explicitly here.
 */
class FuzzDataTest {

    @Test
    void littleEndianDecoding() {
        // 0x0102030405060708 little-endian -> bytes 08 07 06 05 04 03 02 01
        FuzzData fd = new FuzzData(new byte[]{8, 7, 6, 5, 4, 3, 2, 1});
        assertEquals(0x0102030405060708L, fd.getUint64());

        FuzzData f32 = new FuzzData(new byte[]{0x78, 0x56, 0x34, 0x12});
        assertEquals(0x12345678L, f32.getUint32());

        FuzzData f16 = new FuzzData(new byte[]{0x34, 0x12});
        assertEquals(0x1234, f16.getUint16());
    }

    @Test
    void unsignedWidthsAreZeroExtended() {
        // A full-width unsigned 64-bit value must round-trip bit-for-bit (including the sign bit).
        byte[] all = new byte[8];
        java.util.Arrays.fill(all, (byte) 0xFF);
        assertEquals(-1L, new FuzzData(all).getUint64()); // 0xFFFF_FFFF_FFFF_FFFF as a long

        byte[] ff = new byte[4];
        java.util.Arrays.fill(ff, (byte) 0xFF);
        assertEquals(0xFFFF_FFFFL, new FuzzData(ff).getUint32());
    }

    @Test
    void exhaustionReturnsDefaultsInsteadOfThrowing() {
        FuzzData fd = new FuzzData(new byte[]{(byte) 0xAB});
        assertEquals(0xAB, fd.getUint8());
        assertEquals(0, fd.getUint8());          // exhausted
        assertEquals(0, fd.getUint16());         // exhausted
        assertEquals(0L, fd.getUint32());        // exhausted
        assertEquals(0L, fd.getUint64());        // exhausted
        // get(n) with insufficient data returns a zero-filled array of length n (mirrors the C++
        // "null data pointer" signal, which yields a zeroed value), and consumes the remainder.
        assertArrayEquals(new byte[4], fd.get(4));
        assertEquals(0, fd.remaining());
    }

    @Test
    void getIntSelectsWidthByRangeAndStaysInBounds() {
        // range < 256 -> 1 byte.
        assertEquals(5, new FuzzData(new byte[]{5}).getInt(0, 10));
        // range == 65536 is not "< 65536" -> falls through to the 4-byte branch.
        assertEquals(0x1234, new FuzzData(new byte[]{0x34, 0x12, 0x00, 0x00}).getInt(0, 0xFFFF));
        // range < 65536 -> 2 bytes.
        assertEquals(0x1234, new FuzzData(new byte[]{0x34, 0x12}).getInt(0, 0xFFFE));
        // range >= 65536 -> 4 bytes, then reduced modulo the range into [min, max].
        long raw = 0x0A0B0C0DL;
        int range = 1_000_000 + 1;
        assertEquals((int) (raw % range),
                new FuzzData(new byte[]{0x0D, 0x0C, 0x0B, 0x0A}).getInt(0, 1_000_000));
        // Every raw byte maps into [min, max] for a 1-byte range.
        for (int b = 0; b < 256; b++) {
            int v = new FuzzData(new byte[]{(byte) b}).getInt(10, 20);
            assertTrue(v >= 10 && v <= 20, "out of range for raw " + b + ": " + v);
        }
    }

    @Test
    void getIntRejectsEmptyRange() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new FuzzData(new byte[1]).getInt(5, 5));
    }

    @Test
    void splitOnMagicSeparator() {
        byte[] input = ("a" + "\n~~\n" + "bc").getBytes(StandardCharsets.UTF_8);
        List<byte[]> parts = new FuzzData(input).splitIntoStrings();
        assertEquals(2, parts.size());
        assertArrayEquals("a".getBytes(StandardCharsets.UTF_8), parts.get(0));
        assertArrayEquals("bc".getBytes(StandardCharsets.UTF_8), parts.get(1));
    }

    @Test
    void splitWithoutSeparatorYieldsSinglePart() {
        List<byte[]> parts = new FuzzData("hello".getBytes(StandardCharsets.UTF_8)).splitIntoStrings();
        assertEquals(1, parts.size());
        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), parts.get(0));
    }

    @Test
    void splitOfEmptyInputYieldsNothing() {
        // Mirrors C++ FuzzData::splitIntoStrings: an empty buffer returns an empty vector.
        assertTrue(new FuzzData(new byte[0]).splitIntoStrings().isEmpty());
    }

    @Test
    void remainderAsBytesConsumesEverything() {
        FuzzData fd = new FuzzData(new byte[]{1, 2, 3, 4});
        assertEquals(0x0201, fd.getUint16()); // little-endian: bytes 01 02
        assertArrayEquals(new byte[]{3, 4}, fd.remainderAsBytes());
        assertEquals(0, fd.remaining());
    }

    @Test
    void getStringViewReturnsBoundedSlice() {
        // The first byte selects a length in [1,3] via getInt; the returned view is the next
        // `len` bytes when strictly fewer than `len` bytes remain (C++ `ulen < Size`).
        // raw 0 -> len 1, and 3 bytes remain > 1, so the view is the next 1 byte.
        FuzzData fd = new FuzzData(new byte[]{0, 'x', 'y', 'z'});
        assertArrayEquals(new byte[]{'x'}, fd.getStringView(1, 3));
        // raw 2 -> len 3, but only 3 bytes remain, so this returns empty and exhausts the buffer.
        FuzzData strict = new FuzzData(new byte[]{2, 'x', 'y', 'z'});
        assertArrayEquals(new byte[0], strict.getStringView(1, 3));
    }
}