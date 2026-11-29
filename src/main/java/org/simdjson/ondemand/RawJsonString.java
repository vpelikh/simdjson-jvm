package org.simdjson.ondemand;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorOperators;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;

/**
 * A string escaped per JSON rules, terminated with a quote ({@code "}).
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::raw_json_string}
 * ({@code generic/ondemand/raw_json_string.h}, {@code raw_json_string-inl.h}). It holds a
 * view into a JSON document just after the opening quote of a string, and deliberately has
 * little functionality: you can compare it with an unescaped string (byte-by-byte, no
 * unescaping), but for real unescaping you unescape it via the parser's string buffer.
 *
 * <p>The instance stays valid only while the underlying JSON is alive.
 */
public final class RawJsonString {

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** The JSON buffer. */
    private MemorySegment buf;

    /** Byte offset just after the opening quote. */
    private long offset;

    /**
     * Create a new invalid raw JSON string.
     */
    public RawJsonString() {
        this.buf = null;
        this.offset = 0;
    }

    /**
     * Create a raw JSON string pointed at the given location in the JSON.
     *
     * @param buf the JSON buffer
     * @param offset the byte offset just after the opening quote
     */
    RawJsonString(MemorySegment buf, long offset) {
        this.buf = buf;
        this.offset = offset;
    }

    /** The JSON buffer. For internal use. */
    MemorySegment buf() {
        return buf;
    }

    /** The byte offset just after the opening quote. For internal use. */
    long offset() {
        return offset;
    }

    /** Whether the inner pointer is non-null and thus usable. */
    boolean alive() {
        return buf != null;
    }

    /**
     * The character at index {@code i} (unchecked). For a zero-length string, index 0 is the
     * final quote.
     *
     * @param i the byte index
     * @return the byte value at that index
     */
    public byte charAt(int i) {
        return buf.get(BYTE, offset + i);
    }

    /**
     * Whether {@code target} ends with an odd number of backslashes. The last one then escapes
     * the quote that follows the matching bytes in the raw string, so that quote does not end
     * the string, and no key can match such a target. Not inlined: callers check the last byte
     * first, and keys ending in a backslash are rare.
     *
     * <p>Port of the C++ {@code raw_json_string::ends_with_unpaired_backslash}
     * ({@code generic/ondemand/raw_json_string.h}).
     *
     * @param target the bytes to inspect
     * @return whether the trailing run of backslashes has odd length
     */
    private static boolean endsWithUnpairedBackslash(byte[] target) {
        int count = 0;
        while (count < target.length && target[target.length - 1 - count] == '\\') {
            count++;
        }
        return (count & 1) == 1;
    }

    /**
     * Whether a byte-for-byte match must be rejected because {@code target} escapes the closing
     * quote. The last-byte test keeps the counting loop off the common path. Port of the C++
     * {@code raw_json_string::escapes_trailing_quote}.
     *
     * @param target the bytes to inspect
     * @return whether the target escapes the trailing quote
     */
    private static boolean escapesTrailingQuote(byte[] target) {
        return target.length > 0 && target[target.length - 1] == '\\'
                && endsWithUnpairedBackslash(target);
    }

    /**
     * Whether {@code target} is free from unescaped quotes. A quote in first position counts
     * as unescaped: no raw key can start inside another string. Earlier revisions skipped a
     * quote at offset 0; this rule rejects one. Port of the C++
     * {@code raw_json_string::is_free_from_unescaped_quote}
     * ({@code generic/ondemand/raw_json_string-inl.h}).
     *
     * @param target the bytes to inspect
     * @return whether every quote in {@code target} is escaped
     */
    public static boolean isFreeFromUnescapedQuote(byte[] target) {
        int pos = 0;
        while (pos < target.length) {
            int quote = -1;
            for (int i = pos; i < target.length; i++) {
                if (target[i] == '"') {
                    quote = i;
                    break;
                }
            }
            if (quote < 0) {
                return true;
            }
            if (quote == 0 || target[quote - 1] != '\\') {
                return false;
            }
            if (quote > 1 && target[quote - 2] == '\\') {
                int backslashCount = 2;
                for (int i = 3; i <= quote; i++) {
                    if (target[quote - i] == '\\') {
                        backslashCount++;
                    } else {
                        break;
                    }
                }
                if ((backslashCount & 1) == 0) {
                    return false;
                }
            }
            pos = quote + 1;
        }
        return true;
    }

    /**
     * Whether {@code target} (UTF-8 encoded) is free from unescaped quotes. Port of the C++
     * {@code raw_json_string::is_free_from_unescaped_quote(const char *)} overload.
     *
     * @param target the string to inspect
     * @return whether every quote in {@code target} is escaped
     */
    public static boolean isFreeFromUnescapedQuote(String target) {
        return isFreeFromUnescapedQuote(target.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Compare this instance byte-by-byte (no escaping) with {@code target}, returning
     * {@code true} if they are equal on the first {@code target.length()} bytes and this
     * instance has a quote at index {@code target.length()}. Never reads more than
     * {@code length + 1} bytes of this string, and returns {@code false} if it is shorter
     * than {@code target}. A target ending with an unpaired backslash never matches: its last
     * backslash would escape the very quote that terminates the stored key (see
     * {@code {"\"admin":...}}), so that quote does not end the string.
     *
     * <p>Assumption (per {@code raw_json_string::unsafe_is_equal}): {@code target} holds no
     * unescaped quote; call sites that accept arbitrary keys use
     * {@link #unsafeIsEqualKey(byte[], long)} instead.
     *
     * @param target the bytes to compare
     * @return whether they are equal
     */
    public boolean unsafeIsEqual(byte[] target) {
        // Past SIMDJSON_PADDING we can no longer rely on the padding to keep the comparison
        // in bounds, so we must stop at the quote terminating the key.
        if (target.length > SimdjsonConstants.SIMDJSON_PADDING) {
            return isEqual(target);
        }
        // Verify the string is long enough: there must be a quote at index len.
        if (buf.get(BYTE, offset + target.length) != '"') {
            return false;
        }
        return bytesMatch(target) && !escapesTrailingQuote(target);
    }

    /**
     * Compare this instance with a {@link String} target, byte-by-byte (UTF-8 encoded, no
     * escaping). The target must be free of unescaped quote characters to behave correctly,
     * per {@code raw_json_string::unsafe_is_equal}.
     *
     * @param target the string to compare
     * @return whether they are equal
     */
    public boolean unsafeIsEqual(String target) {
        return unsafeIsEqual(target.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Compare this instance, a key, against {@code target} byte-by-byte (no escaping). Unlike
     * {@link #unsafeIsEqual(byte[])}, target may hold unescaped quote characters: it then never
     * matches. The key must be followed by the colon at {@code colon} (its byte offset in the
     * buffer, the one {@code value_iterator::field_value} just checked).
     *
     * <p>Port of the C++ {@code raw_json_string::unsafe_is_equal_key}. A key holding an
     * unescaped quote can only match when its bytes run past the quote closing the raw key.
     * Only whitespace separates that quote from the colon, so such a key runs past the
     * colon: bounding the match by the colon rejects it without searching for a quote.
     *
     * @param target the bytes to compare
     * @param colon the buffer offset of the colon that closes the key
     * @return whether they are equal
     */
    boolean unsafeIsEqualKey(byte[] target, long colon) {
        // Past SIMDJSON_PADDING, isEqual stops at the quote terminating the key.
        if (target.length > SimdjsonConstants.SIMDJSON_PADDING) {
            return isEqual(target);
        }
        long quote = offset + target.length;
        if (buf.get(BYTE, quote) != '"' || !bytesMatch(target)) {
            return false;
        }
        // The bytes of target are followed by a quote. Only whitespace separates the
        // quote closing the key from the colon: a quote right before the colon
        // therefore closes the key, and target is the key.
        if (quote + 1 == colon) {
            return true;
        }
        // Otherwise there is whitespace before the colon, or the quote is escaped
        // (target ends with an unpaired backslash), or target holds an unescaped
        // quote: its bytes then run past the quote closing the key, and so past
        // the colon, which can only be followed by whitespace before a quote.
        return quote < colon && !escapesTrailingQuote(target);
    }

    /**
     * Compare this instance with {@code target} byte-by-byte (no escaping), stopping at the
     * quote that terminates this string: unlike {@link #unsafeIsEqual(byte[])}, a target
     * holding an unescaped quote cannot match. Port of the C++
     * {@code raw_json_string::is_equal(std::string_view)}.
     *
     * @param target the bytes to compare
     * @return whether they are equal
     */
    public boolean isEqual(byte[] target) {
        boolean escaping = false;
        int pos = 0;
        for (; pos < target.length; pos++) {
            if (charAt(pos) != target[pos]) {
                return false;
            }
            // Without inlining through a constant-free target, this is the general path.
            if (target[pos] == '"' && !escaping) {
                // We have reached the end of the raw_json_string but the target is not done.
                return false;
            } else if (target[pos] == '\\') {
                escaping = !escaping;
            } else {
                escaping = false;
            }
        }
        return charAt(pos) == '"' && !escaping;
    }

    /**
     * Compare this instance with a {@link String} target (UTF-8 encoded) without escaping,
     * stopping at the quote that terminates this string. Port of the C++
     * {@code raw_json_string::is_equal(const char *)} overload.
     *
     * @param target the string to compare
     * @return whether they are equal
     */
    public boolean isEqual(String target) {
        return isEqual(target.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Vectorized byte-for-byte comparison of the first {@code target.length()} bytes. */
    private boolean bytesMatch(byte[] target) {
        int len = target.length;
        int vlen = ByteVector.SPECIES_PREFERRED.length();
        int i = 0;
        for (; i + vlen <= len; i += vlen) {
            ByteVector a = ByteVector.fromMemorySegment(
                    ByteVector.SPECIES_PREFERRED, buf, offset + i, ByteOrder.nativeOrder());
            ByteVector b = ByteVector.fromArray(ByteVector.SPECIES_PREFERRED, target, i);
            if (!a.compare(VectorOperators.EQ, b).allTrue()) {
                return false;
            }
        }
        for (; i < len; i++) {
            if (buf.get(BYTE, offset + i) != target[i]) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        if (!alive()) {
            return "null";
        }
        // Read until the closing quote.
        long p = offset;
        while (p < buf.byteSize() && buf.get(BYTE, p) != '"') {
            p++;
        }
        int len = (int) (p - offset);
        byte[] bytes = new byte[len];
        MemorySegment.copy(buf, BYTE, offset, bytes, 0, len);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Consume this string, making it unusable. */
    void consume() {
        buf = null;
    }
}
