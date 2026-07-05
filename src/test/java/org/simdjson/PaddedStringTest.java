package org.simdjson;

import org.junit.jupiter.api.Test;
import org.simdjson.internal.SimdjsonConstants;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaddedStringTest {

    private static final int PADDING = SimdjsonConstants.SIMDJSON_PADDING;

    @Test
    void paddingIsExactly64Bytes() {
        PaddedString padded = PaddedString.of("{}");
        assertEquals(2, padded.length());
        assertEquals(2, padded.size());
        assertEquals(2 + PADDING, padded.capacity());
    }

    @Test
    void paddingBytesAreZero() {
        PaddedString padded = PaddedString.of("[]");
        for (int i = padded.length(); i < padded.capacity(); i++) {
            assertEquals(0, padded.get(i));
        }
    }

    @Test
    void fromStringUsesUtf8() {
        PaddedString padded = PaddedString.of("héllo");
        assertEquals("héllo", padded.asString());
        assertArrayEquals("héllo".getBytes(StandardCharsets.UTF_8), padded.toByteArray());
        assertEquals(padded.length() + PADDING, padded.capacity());
    }

    @Test
    void fromByteArrayCopiesDefensively() {
        byte[] source = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        PaddedString padded = PaddedString.of(source);
        source[0] = 'X';
        assertEquals("{\"a\":1}", padded.asString());
    }

    @Test
    void fromByteArraySlice() {
        byte[] source = "0123456789".getBytes(StandardCharsets.UTF_8);
        PaddedString padded = PaddedString.of(source, 5);
        assertEquals(5, padded.length());
        assertEquals("01234", padded.asString());
    }

    @Test
    void fromInputStream() throws Exception {
        byte[] content = "[1,2,3]".getBytes(StandardCharsets.UTF_8);
        PaddedString padded = PaddedString.of(new ByteArrayInputStream(content));
        assertEquals("[1,2,3]", padded.asString());
        assertEquals(7 + PADDING, padded.capacity());
    }

    @Test
    void fromPath() throws Exception {
        Path temp = Files.createTempFile("padded", ".json");
        try {
            Files.write(temp, "{\"k\":\"v\"}".getBytes(StandardCharsets.UTF_8));
            PaddedString padded = PaddedString.load(temp);
            assertEquals("{\"k\":\"v\"}", padded.asString());
            assertEquals(padded.length() + PADDING, padded.capacity());
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Test
    void fromStringPath() throws Exception {
        Path temp = Files.createTempFile("padded", ".json");
        try {
            Files.write(temp, "true".getBytes(StandardCharsets.UTF_8));
            PaddedString padded = PaddedString.load(temp.toString());
            assertEquals("true", padded.asString());
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Test
    void missingFileReturnsIoError() {
        Path missing = Path.of(System.getProperty("java.io.tmpdir"),
                "simdjson-java-no-such-file-" + java.util.UUID.randomUUID());
        SimdjsonError e = assertThrows(SimdjsonError.class, () -> PaddedString.load(missing));
        assertEquals(ErrorCode.IO_ERROR, e.error());
    }

    @Test
    void emptyHasJustPadding() {
        PaddedString padded = PaddedString.empty();
        assertEquals(0, padded.length());
        assertEquals(PADDING, padded.capacity());
        assertEquals(0, padded.toByteArray().length);
    }

    @Test
    void viewExposesBufferAndPadding() {
        PaddedString padded = PaddedString.of("null");
        PaddedStringView view = padded.view();
        assertEquals("null", view.asString());
        assertEquals(4, view.length());
        assertEquals(4 + PADDING, view.capacity());
        assertEquals(PADDING, view.padding());
    }

    @Test
    void equalsAndHashCodeCompareContentOnly() {
        assertEquals(PaddedString.of("abc"), PaddedString.of("abc"));
        assertEquals(PaddedString.of("abc").hashCode(), PaddedString.of("abc").hashCode());
        assertNotEquals(PaddedString.of("abc"), PaddedString.of("abd"));
    }

    @Test
    void invalidLengthsAreRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> PaddedString.of(new byte[5], -1));
        assertThrows(IndexOutOfBoundsException.class, () -> PaddedString.of(new byte[5], 6));
        assertThrows(IndexOutOfBoundsException.class, () -> PaddedString.of(new byte[5], 3, 5));
        assertThrows(NullPointerException.class, () -> PaddedString.of((byte[]) null));
        assertThrows(NullPointerException.class, () -> PaddedString.of((String) null));
    }

    @Test
    void fromOffsetLengthCopiesRange() {
        byte[] source = "0123456789".getBytes(StandardCharsets.UTF_8);
        PaddedString padded = PaddedString.of(source, 3, 4);
        assertEquals(4, padded.length());
        assertEquals("3456", padded.asString());
        assertEquals(4 + PADDING, padded.capacity());
    }
}