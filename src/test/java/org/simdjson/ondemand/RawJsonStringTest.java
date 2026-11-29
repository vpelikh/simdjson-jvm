package org.simdjson.ondemand;

import jdk.incubator.vector.ByteVector;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    // Mirrors upstream simdjson#2971 (key_ending_in_backslash) at the
    // raw_json_string::unsafe_is_equal level: a target ending with an unpaired backslash must
    // not match a key that continues past an escaped quote; that quote does not end the string.

    /** {@code n} backslashes, spelled without stacking escape pairs. */
    private static String slashes(int n) {
        return "\\".repeat(n);
    }

    @Test
    void rejectsTargetEndingInUnpairedBackslash() {
        // Stored keys of {"\"admin":true,"\\":1}: the escaped-quote key has a quote right
        // behind the leading backslash, exactly where a one-backslash target "terminates".
        assertFalseProbe(slashes(1) + "\"admin", slashes(1));
        // The doubled key still matches its two-byte target (even run of backslashes).
        assertTrueProbe(slashes(2), slashes(2));
        assertFalseProbe(slashes(2), slashes(1));
        // Longer shapes on the same principle: odd trailing runs are rejected even when the
        // bytes line up (mirrors unsafe_is_equal("\\\\\\") in upstream's loop), while an even
        // run inside the key is untouched.
        assertFalseProbe("x" + slashes(3), "x" + slashes(3)); // odd: the last \ escapes the terminator
        assertTrueProbe("y" + slashes(2) + "z", "y" + slashes(2) + "z"); // even run: still matches
    }

    @Test
    void stringOverloadRejectsUnpairedTrailingBackslashToo() {
        // Both public comparison entry points share the guard.
        assertFalse(raw(slashes(1) + "\"admin").unsafeIsEqual(slashes(1)));
        assertTrue(raw(slashes(2)).unsafeIsEqual(slashes(2)));
        assertFalse(raw("x" + slashes(3)).unsafeIsEqual("x" + slashes(3)));
    }

    // Mirrors upstream misc_tests::issue2322: a quote in
    // first position now counts as unescaped, so `"hello\"`, a lone `"` and `":1,` all fail the
    // free-from-quote check.

    @Test
    void isFreeFromUnescapedQuoteMatchesUpstreamExamples() {
        String[] inputs = {"\"hello", "\\\"hello", "\"hello\\\"", "\"", "\":1,",
                           "\"hel\\\"lo\"", "\"hel\\\\lo\"",
                           "\\\"hel\\\\\\\"lo\\\"", "\\\\\"hel\\\\\\\"lo\\\""};
        boolean[] expected = {false, true, false, false, false, false, false, true, false};
        for (int i = 0; i < inputs.length; i++) {
            String input = inputs[i];
            boolean expectedAt = expected[i];
            assertEquals(expectedAt,
                    RawJsonString.isFreeFromUnescapedQuote(input.getBytes(StandardCharsets.UTF_8)),
                    () -> "byte[] check wrong for <" + input + ">");
            assertEquals(expectedAt, RawJsonString.isFreeFromUnescapedQuote(input),
                    () -> "String check wrong for <" + input + ">");
        }
    }

    // The colon-bounded key comparison of unsafe_is_equal_key:
    // over {"a":1,"token":"s3cr3t"}, the needle token": runs past the quote closing the raw
    // key, past the colon, so it must never match, while the real key matches through both
    // the tight and the whitespace-padded colon layouts.

    @Test
    void colonBoundedComparisonRejectsRunawayNeedles() {
        byte[] json = "{\"a\" :1,\"token\":\"s3cr3t\"}".getBytes(StandardCharsets.UTF_8);
        MemorySegment seg = MemorySegment.ofArray(new byte[json.length + 64]);
        MemorySegment.copy(MemorySegment.ofArray(json), 0, seg, 0, json.length);
        String text = new String(json, StandardCharsets.UTF_8);
        int tokenKey = text.indexOf("\"token\"") + 1;   // just after the opening quote
        int tokenColon = text.indexOf(':', tokenKey);
        int aKey = text.indexOf("\"a\"") + 1;
        int aColon = text.indexOf(':', aKey);           // separated by one space

        RawJsonString token = new RawJsonString(seg, tokenKey);
        assertTrue(token.unsafeIsEqualKey("token".getBytes(StandardCharsets.UTF_8), tokenColon));
        // Ends right before the quote that opens the value of "token": runs past the colon.
        assertFalse(token.unsafeIsEqualKey("token\":".getBytes(StandardCharsets.UTF_8), tokenColon));
        assertFalse(token.unsafeIsEqualKey("token\":\"s3cr3t\"".getBytes(StandardCharsets.UTF_8),
                tokenColon));
        // Whitespace between the closing quote and the colon still accepts the exact key.
        RawJsonString a = new RawJsonString(seg, aKey);
        assertTrue(a.unsafeIsEqualKey("a".getBytes(StandardCharsets.UTF_8), aColon));
        assertFalse(a.unsafeIsEqualKey("a\" :1,".getBytes(StandardCharsets.UTF_8), aColon));
    }
}