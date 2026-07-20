package org.simdjson.dom;

import java.util.Objects;

/**
 * A key/value pair in a JSON object.
 *
 * <p>1:1 port of the C++ {@code simdjson::dom::key_value_pair}
 * ({@code include/simdjson/dom/object.h}). A field's unescaped key ({@link #key()})
 * and its value ({@link #value()}).
 */
public record KeyValuePair(String key, DomElement value) {

    /**
     * Create a key/value pair.
     *
     * @param key the unescaped field key
     * @param value the field value
     */
    public KeyValuePair {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
    }
}