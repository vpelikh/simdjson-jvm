package org.simdjson.dom;

/**
 * Specifies where commas should be in table-formatted elements.
 *
 * <p>1:1 port of the C++ {@code enum class table_comma_placement}
 * ({@code dom/fractured_json.h}).
 */
public enum TableCommaPlacement {

    /** Commas come right after the value. */
    BEFORE_PADDING,

    /** Commas come after the column padding, so they line up in their own column. */
    AFTER_PADDING,

    /** Commas come right after the value, except for columns of numbers. */
    BEFORE_PADDING_EXCEPT_NUMBERS
}