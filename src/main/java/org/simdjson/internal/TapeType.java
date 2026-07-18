package org.simdjson.internal;

/**
 * The possible types in the tape.
 *
 * <p>1:1 port of the C++ {@code simdjson::internal::tape_type} enum
 * ({@code include/simdjson/internal/tape_type.h}). Each constant carries the exact
 * 8-bit character tag from C++, which TapeWriter stores in the top byte
 * ({@code val | ((uint64_t)char(type) << 56)}) of each 64-bit tape entry.
 */
public enum TapeType {

    /** The root of the document. */
    ROOT('r'),
    /** The start of an array. */
    START_ARRAY('['),
    /** The start of an object. */
    START_OBJECT('{'),
    /** The end of an array. */
    END_ARRAY(']'),
    /** The end of an object. */
    END_OBJECT('}'),
    /** A string, stored in the document's string buffer. */
    STRING('"'),
    /** A signed 64-bit integer. */
    INT64('l'),
    /** An unsigned 64-bit integer. */
    UINT64('u'),
    /** A double-precision float. */
    DOUBLE('d'),
    /** The boolean {@code true}. */
    TRUE_VALUE('t'),
    /** The boolean {@code false}. */
    FALSE_VALUE('f'),
    /** The null value. */
    NULL_VALUE('n'),
    /** A big (larger than 64-bit) integer, stored as a string in the string buffer. */
    BIGINT('Z');

    /** The 8-bit character tag used to encode this type on the tape. */
    private final int tag;

    TapeType(int tag) {
        this.tag = tag;
    }

    /**
     * The 8-bit character tag used on the tape (the {@code char(type)} value from C++).
     *
     * @return the tag value ({@code 0..255})
     */
    public int tag() {
        return tag;
    }

    /**
     * Look up the {@link TapeType} whose tag matches the given 8-bit value.
     *
     * @param tag the 8-bit character tag
     * @return the matching {@link TapeType}, or {@code null} if no type carries that tag
     */
    public static TapeType fromTag(int tag) {
        for (TapeType type : values()) {
            if (type.tag == tag) {
                return type;
            }
        }
        return null;
    }
}