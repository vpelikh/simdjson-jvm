package org.simdjson.internal;

import jdk.incubator.vector.ShortVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

import java.util.Objects;

/**
 * Shared JSON number and string formatting primitives.
 *
 * <p>Mirrors {@code internal/jsonformatutils.h} and the block string writer in
 * {@code dom/serialization-inl.h}. Java strings use UTF-16, so the vector writer operates
 * on unsigned 16-bit characters rather than UTF-8 bytes. Each block is classified once,
 * then its escape mask is walked without rescanning the block. Unescaped Unicode,
 * including surrogate pairs, is copied verbatim. Short inputs and the final partial
 * block use the scalar writer. The Vector API module is required by this library.
 */
public final class JsonFormatUtils {
    private static final VectorSpecies<Short> SPECIES = ShortVector.SPECIES_PREFERRED;
    private static final String HEX = "0123456789abcdef";

    private JsonFormatUtils() {
    }

    /** Return a quoted and escaped JSON string. */
    public static String escapeString(String unescaped) {
        StringBuilder out = new StringBuilder(Objects.requireNonNull(unescaped).length() + 2);
        writeStringEscaped(out, unescaped);
        return out.toString();
    }

    /** Append a quoted JSON string, using SIMD for full blocks and scalar for the tail. */
    public static void writeStringEscaped(StringBuilder out, String unescaped) {
        writeStringEscapedSimd(out, unescaped);
    }

    /** Append a quoted JSON string using only the scalar implementation. */
    public static void writeStringEscapedScalar(StringBuilder out, String unescaped) {
        Objects.requireNonNull(unescaped, "unescaped");
        out.append('"');
        appendScalar(out, unescaped, 0, 0);
        out.append('"');
    }

    /** Append escaped content without surrounding quotes. */
    public static void appendEscapedContent(StringBuilder out, String unescaped) {
        Objects.requireNonNull(unescaped, "unescaped");
        int length = unescaped.length();
        int i = 0;
        int runStart = 0;
        if (length >= SPECIES.length()) {
            char[] chars = unescaped.toCharArray();
            int bound = SPECIES.loopBound(length);
            for (; i < bound; i += SPECIES.length()) {
                ShortVector block = ShortVector.fromCharArray(SPECIES, chars, i);
                long escapes = block.compare(VectorOperators.ULT, (short) 0x20)
                        .or(block.compare(VectorOperators.EQ, (short) '"'))
                        .or(block.compare(VectorOperators.EQ, (short) '\\')).toLong();
                while (escapes != 0) {
                    int at = i + Long.numberOfTrailingZeros(escapes);
                    out.append(unescaped, runStart, at);
                    appendEscape(out, chars[at]);
                    runStart = at + 1;
                    escapes &= escapes - 1;
                }
            }
        }
        appendScalar(out, unescaped, i, runStart);
    }

    /** Explicit SIMD entry point, with a scalar fallback for short strings and tails. */
    public static void writeStringEscapedSimd(StringBuilder out, String unescaped) {
        Objects.requireNonNull(unescaped, "unescaped");
        out.append('"');
        appendEscapedContent(out, unescaped);
        out.append('"');
    }

    private static void appendScalar(StringBuilder out, String text, int i, int runStart) {
        for (; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == '"' || c == '\\') {
                out.append(text, runStart, i);
                appendEscape(out, c);
                runStart = i + 1;
            }
        }
        out.append(text, runStart, text.length());
    }

    /** Append a JSON escape for a character (Unicode escape if no short escape exists). */
    public static void appendEscape(StringBuilder out, char c) {
        switch (c) {
            case '"' -> out.append("\\\"");
            case '\\' -> out.append("\\\\");
            case '\b' -> out.append("\\b");
            case '\f' -> out.append("\\f");
            case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r");
            case '\t' -> out.append("\\t");
            default -> out.append("\\u")
                    .append(HEX.charAt((c >>> 12) & 15))
                    .append(HEX.charAt((c >>> 8) & 15))
                    .append(HEX.charAt((c >>> 4) & 15))
                    .append(HEX.charAt(c & 15));
        }
    }

    /** Append a signed decimal integer. */
    public static void appendNumber(StringBuilder out, long value) {
        ToChars.appendLong(out, value);
    }

    /** Append an unsigned 64-bit integer held as a raw long bit pattern. */
    public static void appendNumberUnsigned(StringBuilder out, long bits) {
        out.append(Long.toUnsignedString(bits));
    }

    /** Append a finite double. Non-finite values cannot be represented by a JSON number. */
    public static void appendNumber(StringBuilder out, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("JSON numbers must be finite");
        }
        out.append(ToChars.toChars(value));
    }

    /** Trim only the four JSON whitespace characters, as in upstream {@code trim}. */
    public static String trim(String text) {
        int first = 0;
        int last = text.length();
        while (first < last && isWhitespace(text.charAt(first))) {
            first++;
        }
        while (last > first && isWhitespace(text.charAt(last - 1))) {
            last--;
        }
        return text.substring(first, last);
    }

    private static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }
}
