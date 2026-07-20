package org.simdjson.dom;

import org.simdjson.internal.TapeType;

/**
 * The concrete type of a JSON element.
 *
 * <p>1:1 port of the C++ {@code simdjson::dom::element_type} enum
 * ({@code include/simdjson/dom/element.h}). This is the type an element is most easily
 * cast to with {@code get<>}: array, object, signed/unsigned integer, double, string,
 * boolean, null, or big integer.
 *
 * <p>Note that unlike {@link TapeType}, both {@code true} and {@code false} map to a
 * single {@link #BOOL} value, matching C++ {@code element::type()}.
 */
public enum ElementType {

    /** A JSON array, navigable as a {@link DomArray}. */
    ARRAY {
        @Override
        public String label() {
            return "array";
        }
    },
    /** A JSON object, navigable as a {@link DomObject}. */
    OBJECT {
        @Override
        public String label() {
            return "object";
        }
    },
    /** A signed 64-bit integer. */
    INT64 {
        @Override
        public String label() {
            return "int64_t";
        }
    },
    /** An unsigned 64-bit integer (any integer that fits in {@code uint64} but not {@code int64}). */
    UINT64 {
        @Override
        public String label() {
            return "uint64_t";
        }
    },
    /** A double: any number with a {@code .} or {@code e} that fits in a double. */
    DOUBLE {
        @Override
        public String label() {
            return "double";
        }
    },
    /** A string. */
    STRING {
        @Override
        public String label() {
            return "string";
        }
    },
    /** A boolean ({@code true} or {@code false}). */
    BOOL {
        @Override
        public String label() {
            return "bool";
        }
    },
    /** The JSON {@code null} literal. */
    NULL_VALUE {
        @Override
        public String label() {
            return "null";
        }
    },
    /** A big integer (does not fit in 64 bits), stored as a raw digit string. */
    BIGINT {
        @Override
        public String label() {
            return "bigint";
        }
    };

    /**
     * A human-readable name of this element type, matching the C++ {@code operator<<}
     * output for {@code element_type} (e.g. {@code "array"}, {@code "int64_t"}).
     *
     * @return the type label
     */
    public abstract String label();
}