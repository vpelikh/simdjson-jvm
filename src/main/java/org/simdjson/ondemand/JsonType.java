package org.simdjson.ondemand;

/**
 * The type of a JSON value.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::json_type} enum
 * ({@code generic/ondemand/json_type.h}). {@link #UNKNOWN} is returned for a bad token
 * (e.g. {@code NaN}) instead of an error, allowing callers to identify non-valid JSON.
 */
public enum JsonType {
    /** A value that could not be identified as valid JSON (e.g. {@code NaN}). */
    UNKNOWN(0),
    /** A JSON array {@code [ 1, 2, 3 ... ]}. */
    ARRAY(1),
    /** A JSON object {@code { "a": 1, "b": 2, ... }}. */
    OBJECT(2),
    /** A JSON number {@code 1} or {@code -2.3} or {@code 4.5e6}. */
    NUMBER(3),
    /** A JSON string {@code "a"} or {@code "hello world\n"}. */
    STRING(4),
    /** A JSON boolean ({@code true} or {@code false}). */
    BOOLEAN(5),
    /** A JSON {@code null}. */
    NULL(6);

    private final int value;

    JsonType(int value) {
        this.value = value;
    }

    /** The C++ numeric ordinal of this type. */
    public int value() {
        return value;
    }

    @Override
    public String toString() {
        return switch (this) {
            case UNKNOWN -> "unknown";
            case ARRAY -> "array";
            case OBJECT -> "object";
            case NUMBER -> "number";
            case STRING -> "string";
            case BOOLEAN -> "boolean";
            case NULL -> "null";
        };
    }
}
