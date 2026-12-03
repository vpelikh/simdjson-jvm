package org.simdjson.builder;

import org.simdjson.internal.JsonFormatUtils;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.ToChars;

/**
 * A builder for JSON strings representing documents. This is a low-level builder
 * that supports atomic types (Booleans, strings, numbers) as well as the container
 * punctuation (start/end object, start/end array, comma, colon and key/value pairs).
 *
 * <p>Port of the C++ {@code simdjson::builder::string_builder}
 * ({@code generic/builder/json_string_builder.h} and {@code -inl.h}). Unlike the
 * C++ version (whose {@code append} overloads rely on compile-time concepts and
 * static reflection), the Java port exposes the atomic append operations directly
 * plus the punctuation helpers, and provides content escaping and number formatting.
 */
public final class JsonStringBuilder {

    /** Default initial capacity for the internal buffer. */
    public static final int DEFAULT_INITIAL_CAPACITY = 1024;

    private final StringBuilder buffer;
    /** Layout buffer reused for every number appended. */
    private final ToChars.Scratch numberScratch = ToChars.scratch();
    private boolean valid = true;

    /**
     * Create a string builder with the default initial capacity.
     */
    public JsonStringBuilder() {
        this(DEFAULT_INITIAL_CAPACITY);
    }

    /**
     * Create a string builder with the given initial capacity.
     *
     * @param initialCapacity the initial buffer capacity
     */
    public JsonStringBuilder(int initialCapacity) {
        this.buffer = new StringBuilder(Math.max(0, initialCapacity));
    }

    // ------------------------------------------------------------------
    // Atomic appends
    // ------------------------------------------------------------------

    /**
     * Append a number (including Booleans). Booleans are mapped to {@code false} /
     * {@code true}. Integers are converted per the JSON standard. Floating-point
     * numbers are converted to the shortest string that correctly represents them.
     *
     * @param v the numeric value
     */
    public void append(long v) {
        JsonFormatUtils.appendNumber(buffer, v);
    }

    /**
     * Append an unsigned 64-bit value (raw {@code long} bit pattern) as a decimal
     * number.
     */
    public void appendUint64(long v) {
        buffer.append(Long.toUnsignedString(v));
    }

    /**
     * Append a double. JSON has no NaN or Infinity: unless the non-standard
     * extension is compiled in ({@code SIMDJSON_ENABLE_NAN_INF}, off by default),
     * non-finite values are written as {@code null}, as {@code JSON.stringify}
     * does. Mirrors C++ {@code string_builder::append(number_type)} and
     * {@code write_double} ({@code generic/builder/json_string_builder-inl.h}).
     */
    public void append(double v) {
        if (!Double.isFinite(v)) {
            if (!SimdjsonConstants.SIMDJSON_ENABLE_NAN_INF) {
                // JSON has no NaN or Infinity: write null, as JSON.stringify does.
                buffer.append("null");
                return;
            }
            if (Double.isNaN(v)) {
                buffer.append("NaN");
            } else {
                if (v < 0) {
                    buffer.append('-');
                }
                buffer.append("Infinity");
            }
            return;
        }
        ToChars.appendTo(buffer, v, numberScratch);
    }

    /** Append a character verbatim. */
    public void append(char c) {
        buffer.append(c);
    }

    /** Append a raw string (already-valid JSON) verbatim, without escaping. */
    public void append(String raw) {
        buffer.append(raw);
    }

    /** Append a boolean as the atom {@code true} or {@code false}. */
    public void append(boolean b) {
        buffer.append(b);
    }

    /** Append the string {@code null}. */
    public void appendNull() {
        buffer.append("null");
    }

    /**
     * Append the string, escaping it. There is no UTF-8 validation (the check is
     * left to the caller); characters that must be escaped ({@code "}, {@code \},
     * control characters) are escaped.
     */
    public void escapeAndAppend(CharSequence input) {
        writeStringEscaped(input, buffer);
    }

    /**
     * Append the string surrounded by double quotes, after escaping it.
     */
    public void escapeAndAppendWithQuotes(CharSequence input) {
        buffer.append('"');
        writeStringEscaped(input, buffer);
        buffer.append('"');
    }

    /**
     * Append a single character surrounded by double quotes, after escaping it.
     */
    public void escapeAndAppendWithQuotes(char input) {
        buffer.append('"');
        writeStringEscaped(String.valueOf(input), buffer);
        buffer.append('"');
    }

    // ------------------------------------------------------------------
    // Container punctuation
    // ------------------------------------------------------------------

    /** Append the C string directly, without escaping. */
    public void appendRaw(CharSequence input) {
        appendRaw(input, input.length());
    }

    /** Append {@code len} characters from {@code str} verbatim. */
    public void appendRaw(CharSequence str, int len) {
        for (int i = 0; i < len; i++) {
            buffer.append(str.charAt(i));
        }
    }

    /** Append a left brace ({@code &#123;}). */
    public void startObject() {
        buffer.append('{');
    }

    /** Append {@code \}}. */
    public void endObject() {
        buffer.append('}');
    }

    /** Append {@code [}. */
    public void startArray() {
        buffer.append('[');
    }

    /** Append {@code ]}. */
    public void endArray() {
        buffer.append(']');
    }

    /** Append {@code ,}. */
    public void appendComma() {
        buffer.append(',');
    }

    /** Append {@code :}. */
    public void appendColon() {
        buffer.append(':');
    }

    /**
     * Append a key-value pair to the buffer. The key is escaped and surrounded by
     * double quotes; the value is escaped if it is a string.
     *
     * <p>Note this method always treats the value as a {@code String}. For non-string
     * values use {@link #appendKeyValue(CharSequence, long)}, etc.
     */
    public void appendKeyValue(CharSequence key, CharSequence value) {
        escapeAndAppendWithQuotes(key);
        appendColon();
        escapeAndAppendWithQuotes(value);
    }

    /** Append a key-value pair with a {@code long} value. */
    public void appendKeyValue(CharSequence key, long value) {
        escapeAndAppendWithQuotes(key);
        appendColon();
        append(value);
    }

    /** Append a key-value pair with a {@code double} value. */
    public void appendKeyValue(CharSequence key, double value) {
        escapeAndAppendWithQuotes(key);
        appendColon();
        append(value);
    }

    /** Append a key-value pair with a {@code null} value. */
    public void appendKeyValueNull(CharSequence key) {
        escapeAndAppendWithQuotes(key);
        appendColon();
        appendNull();
    }

    /** Append a key-value pair with a {@code boolean} value. */
    public void appendKeyValue(CharSequence key, boolean value) {
        escapeAndAppendWithQuotes(key);
        appendColon();
        append(value);
    }

    // ------------------------------------------------------------------
    // State & output
    // ------------------------------------------------------------------

    /** Clear the content. */
    public void clear() {
        buffer.setLength(0);
        valid = true;
    }

    /**
     * The current size of the written JSON buffer. If an error occurred, returns 0.
     *
     * @return the number of characters written
     */
    public int size() {
        return valid ? buffer.length() : 0;
    }

    /**
     * Whether the builder is in a valid (usable) state. The Java port is always
     * valid unless {@link #clear()} was not needed; kept for API parity with the
     * C++ {@code is_valid}.
     *
     * @return true
     */
    public boolean isValid() {
        return valid;
    }

    /**
     * The current content as a string. If invalid, returns an empty string.
     */
    @Override
    public String toString() {
        return valid ? buffer.toString() : "";
    }

    // ------------------------------------------------------------------
    // Internal escaping
    // ------------------------------------------------------------------

    /** Write the escaped form of {@code input} into {@code out}. */
    private static void writeStringEscaped(CharSequence input, StringBuilder out) {
        JsonFormatUtils.appendEscapedContent(out, input.toString());
    }

    /**
     * Validate that the current output is well-formed JSON (a lightweight check that
     * balanced structural characters are present). Returns true otherwise.
     */
    public boolean validateStructure() {
        if (!valid) {
            return false;
        }
        int depth = 0;
        for (int i = 0; i < buffer.length(); i++) {
            char c = buffer.charAt(i);
            switch (c) {
                case '{', '[' -> depth++;
                case '}', ']' -> depth--;
                default -> {
                }
            }
        }
        return depth == 0;
    }
}