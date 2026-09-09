package org.simdjson.generic.stage2;

import org.simdjson.internal.JsonCharUtilsTables;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Unescape JSON strings: copy a string body (between the opening and closing quotes) from a
 * source buffer to a destination buffer, decoding escape sequences and UTF-8.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage2::stringparsing}
 * ({@code src/generic/stage2/stringparsing.h}). Like the C++, this is a stateless utility with
 * {@code static} methods so the JIT can inline it into the hot {@code TapeBuilder} path.
 *
 * <p>An <em>unescaped string body</em> is {@code src[0.. )}, starting just after the opening
 * quote and terminated by a trailing unescaped quote. {@link #parseString} copies it to
 * {@code dst} (decoding {@code \\uXXXX}, including surrogate pairs, and the simple one-byte
 * escapes) and returns the position just past the final close quote in {@code dst}. On an invalid
 * escape it returns {@code -1}.
 *
 * <p>Source/destination positions are threaded as primitive {@code long}s (the inlined equivalents
 * of the C++ {@code uint8_t *src}/{@code *dst} stack pointers), so the hot loop allocates nothing.
 *
 * <p>The source buffer must be readable for {@code len + SIMDJSON_PADDING} bytes (zero-padded
 * beyond {@code len}) as in C++, because the string scanners read whole SIMD blocks past the last
 * JSON byte. The destination buffer must be large enough for the unescaped output plus
 * {@code SIMDJSON_PADDING}.
 */
public final class StringParsing {

    private StringParsing() {
        // static utility
    }

    /**
     * The escape substitution map: {@code escape_map[c]} is the byte {@code c} maps to when it
     * follows a backslash ({@code "}, {@code \\}, {@code /}, {@code b}, {@code f}, {@code n},
     * {@code r}, {@code t}); {@code 0} means an invalid escape. {@code u} is handled separately.
     */
    private static final int[] ESCAPE_MAP = new int[]{
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, // 0x0.
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0x22, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x2f, // 0x2. " and /
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,

        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, // 0x4.
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x5c, 0, 0, 0, // 0x5. backslash
        0, 0, 0x08, 0, 0, 0, 0x0c, 0, 0, 0, 0, 0, 0, 0, 0x0a, 0, // 0x6. b f n
        0, 0, 0x0d, 0, 0x09, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, // 0x7. r t

        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,

        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    };

    private static final int SUBSTITUTION_CODE_POINT = 0xfffd;

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** Pack the final {@code src} and {@code dst} positions of a unicode-escape handler into a {@code long}. */
    private static long packPositions(long srcPos, long dstPos) {
        return (dstPos << 32) | srcPos;
    }

    /** The destination position carried in a value from {@link #packPositions}. */
    private static long dstOf(long packed) {
        return packed >>> 32;
    }

    /** The source position carried in a value from {@link #packPositions}. */
    private static long srcOf(long packed) {
        return packed & 0xFFFF_FFFFL;
    }

    private static int ubyte(MemorySegment s, long off) {
        return s.get(BYTE, off) & 0xff;
    }

    /**
     * Decode the 4 hex digits following a {@code \\u} into a code point. Port of
     * {@code jsoncharutils::hex_to_u32_nocheck}: each digit is looked up in
     * {@code digit_to_val32} at a pre-shifted offset, and the OR of the four values is the code
     * point (with junk in the high bits if any digit is not hex; that junk is rejected by the
     * caller's planes checks).
     *
     * @param src the string source
     * @param off offset of the {@code \\u} backslash; digits read at {@code off+2..off+5}
     * @return the decoded value
     */
    private static int hexToU32NoCheck(MemorySegment src, long off) {
        int v1 = JsonCharUtilsTables.digit_to_val32[630 + ubyte(src, off + 2)];
        int v2 = JsonCharUtilsTables.digit_to_val32[420 + ubyte(src, off + 3)];
        int v3 = JsonCharUtilsTables.digit_to_val32[210 + ubyte(src, off + 4)];
        int v4 = JsonCharUtilsTables.digit_to_val32[0 + ubyte(src, off + 5)];
        return v1 | v2 | v3 | v4;
    }

    /**
     * Write the UTF-8 encoding of code point {@code cp} into {@code dst} at {@code off}, returning
     * the number of bytes written (0 if the code point is too large / invalid). Port of
     * {@code jsoncharutils::codepoint_to_utf8}; surrogates are assumed handled separately.
     */
    private static int codepointToUtf8(int cp, MemorySegment dst, long off) {
        // C++ takes a uint32_t here. hex_to_u32_nocheck sets all high 16 bits when any of the
        // four digits is not hex, so an invalid backslash-u escape arrives as 0xFFFFFFFF, i.e.
        // -1 as a Java int. Treating that as signed would satisfy `cp <= 0x7F` and write a byte
        // instead of failing; reject anything negative or beyond the Unicode range exactly as
        // the C++ `cp <= 0x10FFFF` guard (with an unsigned cp) does.
        if (cp < 0 || cp > 0x10FFFF) {
            return 0;
        }
        if (cp <= 0x7F) {
            dst.set(BYTE, off, (byte) cp);
            return 1;
        }
        if (cp <= 0x7FF) {
            dst.set(BYTE, off, (byte) ((cp >> 6) + 192));
            dst.set(BYTE, off + 1, (byte) ((cp & 63) + 128));
            return 2;
        } else if (cp <= 0xFFFF) {
            dst.set(BYTE, off, (byte) ((cp >> 12) + 224));
            dst.set(BYTE, off + 1, (byte) (((cp >> 6) & 63) + 128));
            dst.set(BYTE, off + 2, (byte) ((cp & 63) + 128));
            return 3;
        } else if (cp <= 0x10FFFF) {
            dst.set(BYTE, off, (byte) ((cp >> 18) + 240));
            dst.set(BYTE, off + 1, (byte) (((cp >> 12) & 63) + 128));
            dst.set(BYTE, off + 2, (byte) (((cp >> 6) & 63) + 128));
            dst.set(BYTE, off + 3, (byte) ((cp & 63) + 128));
            return 4;
        }
        return 0;
    }

    /**
     * Handle a {@code \\uXXXX} escape at {@code srcPos} (the backslash), advancing {@code src} by
     * 6 (or 12 for a surrogate pair) and {@code dst} by the UTF-8 length written. Port of
     * {@code handle_unicode_codepoint}.
     *
     * @param src the string source; digits read at {@code srcPos+2..+5} (the {@code u} is at
     *            {@code srcPos+1})
     * @param srcPos source position of the {@code \\u} backslash
     * @param dst the destination buffer
     * @param dstPos destination position at which to write
     * @return on success, the packed ({@code dstPos}, {@code srcPos}) pair ({@link #dstOf} /
     *         {@link #srcOf}); on an invalid (non-replaced) code point, {@code -1}
     */
    private static long handleUnicodeCodepoint(MemorySegment src, long srcPos, MemorySegment dst, long dstPos,
                                               boolean allowReplacement) {
        int codePoint = hexToU32NoCheck(src, srcPos);
        srcPos += 6;

        // If we found a high surrogate, we must check for a low surrogate for characters
        // outside the Basic Multilingual Plane.
        if (codePoint >= 0xd800 && codePoint < 0xdc00) {
            long srcData = srcPos;
            // ((src[0] << 8) | src[1]) == ('\\' << 8 | 'u')
            boolean isBackslashU = ((ubyte(src, srcData) << 8) | ubyte(src, srcData + 1)) == (('\\' << 8) | ('u'));
            if (!isBackslashU) {
                if (!allowReplacement) {
                    return -1;
                }
                codePoint = SUBSTITUTION_CODE_POINT;
            } else {
                int codePoint2 = hexToU32NoCheck(src, srcData);
                int lowBit = codePoint2 - 0xdc00;
                if (lowBit >> 10 != 0) {
                    if (!allowReplacement) {
                        return -1;
                    }
                    codePoint = SUBSTITUTION_CODE_POINT;
                } else {
                    codePoint = (((codePoint - 0xd800) << 10) | lowBit) + 0x10000;
                    srcPos += 6;
                }
            }
        } else if (codePoint >= 0xdc00 && codePoint <= 0xdfff) {
            // A low surrogate not preceded by a high surrogate is an error.
            if (!allowReplacement) {
                return -1;
            }
            codePoint = SUBSTITUTION_CODE_POINT;
        }
        int offset = codepointToUtf8(codePoint, dst, dstPos);
        dstPos += offset;
        return offset > 0 ? packPositions(srcPos, dstPos) : -1;
    }

    /**
     * Handle a {@code \\uXXXX} escape using the wobbly (WTF-8) convention, which replaces invalid
     * sequences rather than rejecting them. Port of {@code handle_unicode_codepoint_wobbly}. Same
     * packing contract as {@link #handleUnicodeCodepoint}.
     */
    private static long handleUnicodeCodepointWobbly(MemorySegment src, long srcPos, MemorySegment dst, long dstPos) {
        int codePoint = hexToU32NoCheck(src, srcPos);
        srcPos += 6;
        if (codePoint >= 0xd800 && codePoint < 0xdc00) {
            long srcData = srcPos;
            boolean isBackslashU = ((ubyte(src, srcData) << 8) | ubyte(src, srcData + 1)) == (('\\' << 8) | ('u'));
            if (isBackslashU) {
                int codePoint2 = hexToU32NoCheck(src, srcData);
                int lowBit = codePoint2 - 0xdc00;
                if (lowBit >> 10 == 0) {
                    codePoint = (((codePoint - 0xd800) << 10) | lowBit) + 0x10000;
                    srcPos += 6;
                }
            }
        }
        int offset = codepointToUtf8(codePoint, dst, dstPos);
        dstPos += offset;
        return offset > 0 ? packPositions(srcPos, dstPos) : -1;
    }

    /**
     * Unescape a valid UTF-8 string from {@code src} to {@code dst}, stopping at the terminating
     * unescaped quote. Port of {@code stringparsing::parse_string}: on success returns the
     * {@code dst} position just past the final close quote ({@code -1} on an invalid escape).
     * {@code srcPos} starts just after the opening quote.
     *
     * @param src   the string source (readable for MP_PADDING past the end)
     * @param srcPos source offset, just after the opening quote
     * @param dst   the destination buffer
     * @param dstPos destination offset at which to start writing
     * @param allowReplacement whether invalid unicode is replaced by U+FFFD
     * @return the final {@code dst} position (just past the close quote), or {@code -1} on error
     */
    public static long parseString(MemorySegment src, long srcPos, MemorySegment dst, long dstPos,
                                   boolean allowReplacement) {
        int bp = BackslashAndQuote.bytesProcessed();
        while (true) {
            long r = BackslashAndQuote.scan(src, srcPos, dst, dstPos);
            int action = BackslashAndQuote.action(r);
            // If the next thing is the end quote, copy and return
            if (action == BackslashAndQuote.ACTION_QUOTE_FIRST) {
                // we encountered quotes first; move dst to point at the quote and exit
                return dstPos + BackslashAndQuote.index(r);
            }
            if (action == BackslashAndQuote.ACTION_BACKSLASH) {
                int bsDist = BackslashAndQuote.index(r);
                int escapeChar = ubyte(src, srcPos + bsDist + 1);
                if (escapeChar == 'u') {
                    // move src/dst up to the start; they'll be further adjusted in the unicode handler
                    // Decode adjacent Unicode escapes without returning to the
                    // quote-and-backslash scanner between code points.
                    do {
                        long packed = handleUnicodeCodepoint(
                                src, srcPos + bsDist, dst, dstPos + bsDist, allowReplacement);
                        if (packed < 0) {
                            return -1;
                        }
                        srcPos = srcOf(packed);
                        dstPos = dstOf(packed);
                        bsDist = 0;
                    } while (ubyte(src, srcPos) == '\\' && ubyte(src, srcPos + 1) == 'u');
                } else {
                    int escapeResult = ESCAPE_MAP[escapeChar];
                    if (escapeResult == 0) {
                        return -1; // bogus escape value is an error
                    }
                    dst.set(BYTE, dstPos + bsDist, (byte) escapeResult);
                    srcPos += bsDist + 2;
                    dstPos += bsDist + 1;
                }
            } else {
                // neither quote nor backslash: advance by the full scan width
                srcPos += bp;
                dstPos += bp;
            }
        }
    }

    /**
     * Bounds-safe variant of {@link #parseString} for input buffers that are NOT padded to
     * {@code len + SIMDJSON_PADDING} bytes ({@code buf_end} is one past the last readable input
     * byte, i.e. {@code buf + len}). Port of C++ {@code stringparsing::parse_string_safe}.
     *
     * <p>It behaves exactly like {@code parseString} while at least {@code SIMDJSON_PADDING}
     * bytes away from {@code buf_end} (so every speculative SIMD read stays in bounds); once
     * within the final {@code SIMDJSON_PADDING} bytes it copies the few remaining bytes into a
     * space-padded scratch buffer and finishes with the regular {@code parseString}. The {@code
     * + 12} margin covers {@code handle_unicode_codepoint}'s worst-case lookahead.
     *
     * <p>Correctness relies on stage 1 having validated the string, so the unescaped closing
     * quote is within {@code [src, buf_end)} and hence inside the copied scratch.
     *
     * @param src    the string source (NOT guaranteed to be SIMDJSON_PADDING-padded)
     * @param srcPos source offset just after the opening quote
     * @param dst    the destination buffer
     * @param dstPos destination offset at which to start writing
     * @param allowReplacement whether invalid unicode is replaced by U+FFFD
     * @param bufEnd one past the last readable source byte ({@code buf + len})
     * @return the final {@code dst} position, or {@code -1} on an invalid escape
     */
    public static long parseStringSafe(MemorySegment src, long srcPos, MemorySegment dst, long dstPos,
                                       boolean allowReplacement, long bufEnd) {
        int bp = BackslashAndQuote.bytesProcessed();
        // Far from the end: identical to parseString's loop. The SIMDJSON_PADDING + 12 guard
        // ensures copy_and_find and the escape/Unicode look-aheads never read past bufEnd.
        while (srcPos + SimdjsonConstants.SIMDJSON_PADDING + 12 <= bufEnd) {
            long r = BackslashAndQuote.scan(src, srcPos, dst, dstPos);
            int action = BackslashAndQuote.action(r);
            if (action == BackslashAndQuote.ACTION_QUOTE_FIRST) {
                return dstPos + BackslashAndQuote.index(r);
            }
            if (action == BackslashAndQuote.ACTION_BACKSLASH) {
                int bsDist = BackslashAndQuote.index(r);
                int escapeChar = ubyte(src, srcPos + bsDist + 1);
                if (escapeChar == 'u') {
                    long packed = handleUnicodeCodepoint(src, srcPos + bsDist, dst, dstPos + bsDist, allowReplacement);
                    if (packed < 0) {
                        return -1;
                    }
                    srcPos = srcOf(packed);
                    dstPos = dstOf(packed);
                } else {
                    int escapeResult = ESCAPE_MAP[escapeChar];
                    if (escapeResult == 0) {
                        return -1; // bogus escape value is an error
                    }
                    dst.set(BYTE, dstPos + bsDist, (byte) escapeResult);
                    srcPos += bsDist + 2;
                    dstPos += bsDist + 1;
                }
            } else {
                srcPos += bp;
                dstPos += bp;
            }
        }
        // Within the final SIMDJSON_PADDING bytes: copy what remains (< SIMDJSON_PADDING) into a
        // space-padded scratch (spaces are neither quote nor backslash) and finish with the
        // regular parseString. Size at 3x for a comfortable margin. Fill-then-copy mirrors the C++
        // memset+memcpy and is vectorized by the JIT, unlike a per-byte loop.
        long remaining = bufEnd - srcPos;
        MemorySegment scratch = MemorySegment.ofArray(new byte[SimdjsonConstants.SIMDJSON_PADDING * 3]);
        scratch.fill((byte) ' ');
        MemorySegment.copy(src, srcPos, scratch, 0, remaining);
        return parseString(scratch, 0, dst, dstPos, allowReplacement);
    }

    /**
     * Wobbly variant of {@link #parseString}: invalid unicode is replaced rather than rejected.
     * The packed-position return contract matches {@link #parseString}.
     */
    public static long parseWobblyString(MemorySegment src, long srcPos, MemorySegment dst, long dstPos) {
        int bp = BackslashAndQuote.bytesProcessed();
        while (true) {
            long r = BackslashAndQuote.scan(src, srcPos, dst, dstPos);
            int action = BackslashAndQuote.action(r);
            if (action == BackslashAndQuote.ACTION_QUOTE_FIRST) {
                return dstPos + BackslashAndQuote.index(r);
            }
            if (action == BackslashAndQuote.ACTION_BACKSLASH) {
                int bsDist = BackslashAndQuote.index(r);
                int escapeChar = ubyte(src, srcPos + bsDist + 1);
                if (escapeChar == 'u') {
                    long packed = handleUnicodeCodepointWobbly(src, srcPos + bsDist, dst, dstPos + bsDist);
                    if (packed < 0) {
                        return -1;
                    }
                    srcPos = srcOf(packed);
                    dstPos = dstOf(packed);
                } else {
                    int escapeResult = ESCAPE_MAP[escapeChar];
                    if (escapeResult == 0) {
                        return -1;
                    }
                    dst.set(BYTE, dstPos + bsDist, (byte) escapeResult);
                    srcPos += bsDist + 2;
                    dstPos += bsDist + 1;
                }
            } else {
                srcPos += bp;
                dstPos += bp;
            }
        }
    }

    /**
     * Unescape a string body in {@code src} (starting just after the opening quote, terminated by
     * an unescaped quote) into {@code dst}. Port of the C++ {@code parse_string} entry used by
     * {@code TapeBuilder}.
     *
     * @param src   the string source {@link MemorySegment}, readable for at least
     *              {@code srcLen + SIMDJSON_PADDING} padded bytes
     * @param dst   the destination segment, writable for at least {@code srcLen + SIMDJSON_PADDING} bytes
     * @param allowReplacement whether invalid unicode is replaced by U+FFFD
     * @return the number of bytes written to {@code dst} (position just past the final close quote),
     *         or {@code -1} on an invalid escape
     */
    public static long parseStringBody(MemorySegment src, MemorySegment dst, boolean allowReplacement) {
        return parseString(src, 0, dst, 0, allowReplacement);
    }

    /**
     * Wobbly variant of {@link #parseStringBody}: invalid unicode is replaced rather than rejected.
     */
    public static long parseWobblyStringBody(MemorySegment src, MemorySegment dst) {
        return parseWobblyString(src, 0, dst, 0);
    }
}