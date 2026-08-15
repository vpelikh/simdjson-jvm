package org.simdjson.dom;


/**
 * Compact re-serialization of parsed DOM values, mirroring {@code dom/serialization.h}.
 * Iteration order and duplicate object keys are preserved. Numeric values are written
 * from their tape payloads, not from the original input spelling. The returned string
 * is owned by the caller and remains usable after the parser closes or is reused.
 *
 * <p>This mirrors the C++ free functions {@code simdjson::to_string} / {@code simdjson::minify},
 * which instantiate {@code internal::string_builder<mini_formatter>} and walk the element's tape
 * entries. The walk itself lives in {@link DomSerializer} (the builder), which is a friend of the
 * DOM types just as the C++ builder is a friend of {@code dom::element}.
 */
public final class DomSerialization {
    private DomSerialization() {
    }

    /** Serialize a value directly from its tape entries. */
    public static String serialize(DomElement value) {
        return DomSerializer.toJsonString(value);
    }

    /** Alias for {@link #serialize(DomElement)}. */
    public static String toJsonString(DomElement value) {
        return serialize(value);
    }

    /** Serialize the array and its children in tape order. */
    public static String serialize(DomArray value) {
        return DomSerializer.toJsonString(value);
    }

    /** Serialize every field, including duplicate keys, in tape order. */
    public static String serialize(DomObject value) {
        return DomSerializer.toJsonString(value);
    }

    /**
     * Pretty-print a value with indentation. Mirrors the C++ free function
     * {@code simdjson::prettify} ({@code internal::string_builder<pretty_formatter>}).
     *
     * @param value the value
     * @return the indented JSON text
     */
    public static String prettify(DomElement value) {
        return DomSerializer.prettify(value);
    }

    /**
     * Pretty-print an array with indentation.
     *
     * @param value the array
     * @return the indented JSON text
     */
    public static String prettify(DomArray value) {
        return DomSerializer.prettify(value);
    }

    /**
     * Pretty-print an object with indentation.
     *
     * @param value the object
     * @return the indented JSON text
     */
    public static String prettify(DomObject value) {
        return DomSerializer.prettify(value);
    }
}
