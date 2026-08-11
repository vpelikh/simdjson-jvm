package org.simdjson.internal;

/**
 * Kind of value found in a table column across all rows that have one.
 *
 * <p>1:1 port of the C++ {@code enum class table_column_type}
 * ({@code internal/json_structure_analyzer.h}).
 */
public enum TableColumnType {

    /** No value seen yet, or only {@code null}s (which do not set a kind). */
    UNKNOWN,

    /** A string, bool, or (non-number) scalar. */
    SIMPLE,

    /** A number. */
    NUMBER,

    /** An array. */
    ARRAY,

    /** An object. */
    OBJECT,

    /** Rows disagree on kind. */
    MIXED
}