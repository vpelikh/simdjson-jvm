package org.simdjson.generic.stage1;

/**
 * A scalar, incremental UTF-8 validator (no SIMD). Used to compare against the lookup4 kernel and,
 * if faster, to replace the non-ASCII validation path.
 *
 * <p>Standard UTF-8 rules: lead bytes 0xC2-0xF4 with the correct continuation counts, rejecting
 * overlong encodings, surrogates (0xED 0xA0-0xBF), and codepoints above U+10FFFF (0xF4 0x90-0xBF).
 * State (continuations still expected, and the valid range for the next continuation) is carried
 * across blocks so validation can run block-by-block.
 */
final class ScalarUtf8 {

    private int remaining;
    private int nextLower = 0x80;
    private int nextUpper = 0xBF;
    private boolean error;

    void reset() {
        remaining = 0;
        nextLower = 0x80;
        nextUpper = 0xBF;
        error = false;
    }

    void next(int b) {
        if (error) {
            return;
        }
        if (remaining == 0) {
            if (b < 0x80) {
                return; // ASCII
            }
            if (b >= 0xC2 && b <= 0xDF) {
                remaining = 1;
                nextLower = 0x80;
                nextUpper = 0xBF;
                return;
            }
            if (b == 0xE0) {
                remaining = 2;
                nextLower = 0xA0; // reject overlong
                nextUpper = 0xBF;
                return;
            }
            if (b >= 0xE1 && b <= 0xEC) {
                remaining = 2;
                nextLower = 0x80;
                nextUpper = 0xBF;
                return;
            }
            if (b == 0xED) {
                remaining = 2;
                nextLower = 0x80;
                nextUpper = 0x9F; // reject surrogates
                return;
            }
            if (b >= 0xEE && b <= 0xEF) {
                remaining = 2;
                nextLower = 0x80;
                nextUpper = 0xBF;
                return;
            }
            if (b == 0xF0) {
                remaining = 3;
                nextLower = 0x90; // reject overlong
                nextUpper = 0xBF;
                return;
            }
            if (b >= 0xF1 && b <= 0xF3) {
                remaining = 3;
                nextLower = 0x80;
                nextUpper = 0xBF;
                return;
            }
            if (b == 0xF4) {
                remaining = 3;
                nextLower = 0x80;
                nextUpper = 0x8F; // reject > U+10FFFF
                return;
            }
            error = true; // 0x80-0xC1, 0xF5-0xFF
            return;
        }
        // continuation expected
        if (b >= nextLower && b <= nextUpper) {
            remaining--;
            nextLower = 0x80;
            nextUpper = 0xBF; // subsequent continuations are plain
        } else {
            error = true;
        }
    }

    boolean hasError() {
        return error;
    }

    boolean incomplete() {
        return remaining != 0;
    }

    int remaining() {
        return remaining;
    }
}