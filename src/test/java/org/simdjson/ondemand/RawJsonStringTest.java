package org.simdjson.ondemand;

import jdk.incubator.vector.ByteVector;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary test for {@link RawJsonString#unsafeIsEqual(byte[])}. The implementation is
 * vectorized with {@link ByteVector} (by {@code RawJsonString}), so this exercises the
 * lane-width threshold and the scalar tail, plus the leading-terminal-quote guard.
 */
class RawJsonStringTest {

    private static final int SIMD_LEN = ByteVector.SPECIES_PREFERRED.length();

    private static RawJsonString raw(String content) {
        // raw_json_string points at the byte just after the opening quote of a *quoted* JSON
        // value; it expects offset+len to be the closing quote. Put it in a padded segment so
        // the SIMD path (which reads a full vector) stays in bounds.
        MemorySegment seg = MemorySegment.ofArray(new byte[content.length() + 1 + ByteVector.SPECIES_PREFERRED.length()]);
        byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
        MemorySegment.copy(MemorySegment.ofArray(contentBytes), 0, seg, 0, contentBytes.length);
        seg.set(ValueLayout.JAVA_BYTE, contentBytes.length, (byte) '"');
        return new RawJsonString(seg, 0);
    }

    @Test
    void matchesExactContent() {
        assertTrueProbe("", "");
        assertTrueProbe("a", "a");
        assertTrueProbe("hello", "hello");
        // Spans exactly ONE full SIMD vector.
        assertTrueProbe("x".repeat(SIMD_LEN), "x".repeat(SIMD_LEN));
        // Spans more than one vector plus a scalar tail.
        String longKey = "key-".repeat(SIMD_LEN + 3);
        assertTrueProbe(longKey, longKey);
    }

    @Test
    void scalarTailAndPartialVector() {
        // Content of length SIMD_LEN-1 (no full vector), SIMD_LEN (one full vector),
        // SIMD_LEN+1 (one vector + tail), SIMD_LEN+SIMD_LEN (two full vectors).
        for (int len : new int[]{SIMD_LEN - 1, SIMD_LEN, SIMD_LEN + 1, SIMD_LEN * 2, SIMD_LEN * 2 + 1}) {
            String key = "abcdef".repeat(len / 6 + 1).substring(0, len);
            assertTrueProbe(key, key);
        }
    }

    @Test
    void rejectsShorterContentAtTerminalQuote() {
        // Content is exactly the length of target, so quoting check passes only if the
        // quote sits at index target.length().
        assertTrueProbe("short", "short");
        // target one longer: the quote is now at index 5 != 6, so must be false.
        assertFalse(raw("short").unsafeIsEqual("shortx".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsMismatchInFirstVector() {
        assertFalseProbe("abcdefghijklmnop", "abcdefghijklmnox");
    }

    @Test
    void rejectsMismatchInScalarTail() {
        String base = "x".repeat(SIMD_LEN + 4);
        assertFalseProbe(base, base.substring(0, base.length() - 1) + "y");
    }

    @Test
    void rejectsMismatchVeryQuickly() {
        assertFalseProbe("z", "a");
    }

    private static void assertTrueProbe(String content, String target) {
        assertTrue(raw(content).unsafeIsEqual(target.getBytes(StandardCharsets.UTF_8)),
                () -> "expected equal for content=<" + content + "> target=<" + target + ">");
    }

    private static void assertFalseProbe(String content, String target) {
        assertFalse(raw(content).unsafeIsEqual(target.getBytes(StandardCharsets.UTF_8)),
                () -> "expected NOT equal for content=<" + content + "> target=<" + target + ">");
    }
}