package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the SIMD UTF-8 validator ({@link Utf8Validator} / {@link Utf8Lookup4}).
 */
class Utf8ValidatorTest {

    private static boolean validate(String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        // Pad to a 64-byte multiple so the lookup4 reader can safely load full blocks.
        return Utf8Validator.validateUtf8(MemorySegment.ofArray(bytes), bytes.length);
    }

    private static boolean validateBytes(byte[] bytes) {
        return Utf8Validator.validateUtf8(MemorySegment.ofArray(bytes), bytes.length);
    }

    @Test
    void plainAsciiIsValid() {
        assertTrue(validate("{\"a\":[1,2,true]}"));
    }

    @Test
    void emptyIsValid() {
        assertTrue(validate(""));
    }

    @Test
    void multibyteUtf8IsValid() {
        assertTrue(validate("\"héllo wörld ✅ 你好\""));
    }

    @Test
    void overlongEncodingIsInvalid() {
        // 0xC0 0xAF is an overlong 2-byte encoding of '/'.
        assertFalse(validateBytes(new byte[]{0x22, (byte) 0xC0, (byte) 0xAF, 0x22}));
    }

    @Test
    void surrogateRangeIsInvalid() {
        // 0xED 0xA0 0x80 = U+D800 (a UTF-16 surrogate), invalid in UTF-8.
        assertFalse(validateBytes(new byte[]{(byte) 0xED, (byte) 0xA0, (byte) 0x80}));
    }

    @Test
    void truncatedMultibyteAtEofIsInvalid() {
        // A 3-byte sequence cut off after the lead byte and first continuation.
        assertFalse(validateBytes(new byte[]{(byte) 0xE4, (byte) 0xBD}));
    }

    @Test
    void loneContinuationIsInvalid() {
        assertFalse(validateBytes(new byte[]{(byte) 0x80}));
    }
}