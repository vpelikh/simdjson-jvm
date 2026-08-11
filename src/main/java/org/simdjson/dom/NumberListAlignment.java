package org.simdjson.dom;

/**
 * Options for how lists or columns of numbers should be aligned.
 *
 * <p>1:1 port of the C++ {@code enum class number_list_alignment}
 * ({@code dom/fractured_json.h}).
 */
public enum NumberListAlignment {

    /** Left-aligns numbers. */
    LEFT,

    /** Right-aligns numbers. */
    RIGHT
}