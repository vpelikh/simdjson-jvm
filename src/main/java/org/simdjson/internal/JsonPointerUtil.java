package org.simdjson.internal;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

/**
 * Internal helpers for JSON pointer (RFC 6901) navigation, mirroring the C++ helpers in
 * {@code jsonpathutil.h} and the inline pointer parsing in the DOM array/object code.
 *
 * <p>{@link #parseArrayPrefix} is a 1:1 port of {@code internal::parse_json_pointer_array_index}
 * ({@code jsonpathutil.h}), preserving its error-code semantics:
 * <ul>
 *   <li>a non-digit token on an array (a field name) is {@link ErrorCode#INCORRECT_TYPE};</li>
 *   <li>a leading {@code 0} followed by more digits ("01") is
 *       {@link ErrorCode#INVALID_JSON_POINTER};</li>
 *   <li>an unsigned overflow while accumulating the index is
 *       {@link ErrorCode#INDEX_OUT_OF_BOUNDS};</li>
 *   <li>an empty fragment is {@link ErrorCode#INVALID_JSON_POINTER}.</li>
 * </ul>
 */
public final class JsonPointerUtil {

    private JsonPointerUtil() {
        // no instantiation
    }

    /**
     * A successfully parsed array-index prefix.
     *
     * @param index the parsed unsigned index
     * @param consumedBytes the number of bytes consumed before the next {@code '/'} or the
     *        end of the fragment
     */
    public record ArrayIndex(long index, int consumedBytes) {
    }

    /**
     * Parse a leading array index from a JSON pointer fragment, mirroring
     * {@code internal::parse_json_pointer_array_index}.
     *
     * @param s a pointer fragment beginning at the index characters (no leading {@code '/'})
     * @return the parsed index and byte count
     * @throws SimdjsonError on any error ({@link ErrorCode#INCORRECT_TYPE},
     *         {@link ErrorCode#INVALID_JSON_POINTER} or {@link ErrorCode#INDEX_OUT_OF_BOUNDS})
     */
    public static ArrayIndex parseArrayPrefix(String s) {
        // Holds the parsed index as unsigned 64-bit bits, mirroring C++ size_t. Like the
        // rest for unsigned values (e.g. DomElement#getUint64), the value may appear
        // negative when interpreted as a signed long, but only ever reaches bit 63 after the
        // preceding overflow check guarantees the result fits in 64 bits.
        long value = 0;
        int i = 0;
        if (s.isEmpty()) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        for (; i < s.length() && s.charAt(i) != '/'; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                // A non-digit in an array index: we're trying to get a field in an object.
                throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
            }
            // 0 followed by other digits is invalid.
            if (i > 0 && s.charAt(0) == '0') {
                throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
            }
            int digit = c - '0';
            // Overflow check mirrors C++ exactly, in unsigned 64-bit arithmetic:
            //   if (array_index > (SIZE_MAX - digit) / 10) return INDEX_OUT_OF_BOUNDS;
            // (2^64 - 1 - digit) / 10 is computed via divideUnsigned on -1 - digit, since
            // -1 as a signed long is the bit pattern 2^64 - 1.
            long threshold = Long.divideUnsigned(-1L - digit, 10L);
            if (Long.compareUnsigned(value, threshold) > 0) {
                throw new SimdjsonError(ErrorCode.INDEX_OUT_OF_BOUNDS);
            }
            // unsigned value = value * 10 + digit. Java signed multiplication wraps to give
            // the correct low 64 bits, which equal the exact result because the check above
            // guarantees value * 10 + digit <= 2^64 - 1.
            value = value * 10L + digit;
        }
        // Empty string is invalid; so is a "/" with no digits before it.
        if (i == 0) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        return new ArrayIndex(value, i);
    }

    /**
     * Whether a JSON pointer is well-formed, mirroring {@code internal::is_pointer_well_formed}
     * ({@code dom/element-inl.h}). A pointer is well-formed when it starts with {@code '/'}
     * and contains no invalid {@code ~} escape sequences (a {@code ~} must be followed by
     * {@code 0} or {@code 1}).
     *
     * @param jsonPointer the JSON pointer (must be non-empty)
     * @return {@code true} if the pointer is well-formed
     */
    public static boolean isPointerWellFormed(String jsonPointer) {
        // Mirrors C++ is_pointer_well_formed exactly: no empty-string guard (C++ dereferences
        // json_pointer[0]; empty is UB there). Callers must pass a non-empty pointer.
        if (jsonPointer.charAt(0) != '/') {
            return false;
        }
        int escape = jsonPointer.indexOf('~');
        if (escape < 0) {
            return true;
        }
        if (escape == jsonPointer.length() - 1) {
            return false;
        }
        char next = jsonPointer.charAt(escape + 1);
        if (next != '0' && next != '1') {
            return false;
        }
        return true;
    }
}