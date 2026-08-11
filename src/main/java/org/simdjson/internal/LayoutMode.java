package org.simdjson.internal;

/**
 * Layout mode for fractured JSON formatting.
 *
 * <p>1:1 port of the C++ {@code simdjson::internal::layout_mode}
 * ({@code internal/json_structure_analyzer.h}).
 */
public enum LayoutMode {

    /** Single line: {@code [1, 2, 3]} or {@code {"a": 1}}. */
    SINGLE_LINE,

    /** Multiple items per line with breaks. */
    COMPACT_MULTILINE,

    /** Tabular format for arrays of similar objects. */
    TABLE,

    /** Traditional multi-line with indentation. */
    EXPANDED
}