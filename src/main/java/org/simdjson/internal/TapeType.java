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
     * Tag-to-constant lookup, indexed by the 8-bit tape tag.
     *
     * <p>Every tape entry is decoded through {@link #fromTag(int)} ({@code TapeRef.tapeRefType} →
     * {@code DomElement.type}), so a traversal pays roughly one lookup per node plus one per skipped
     * container. The scan this replaces was linear in the number of constants <em>and</em>
     * allocated on every call, because {@link #values()} clones the enum's backing array: on a
     * {@code twitter.json} DOM walk that measured 22.8% of the CPU samples and 59.9% of the
     * allocated bytes (5.2 MB per document). Indexing by tag is constant-time and allocation-free.
     * C++ needs neither loop nor clone — it casts the tag byte straight to the enumeration.
     */
    private static final TapeType[] BY_TAG = table();

    private static TapeType[] table() {
        TapeType[] byTag = new TapeType[256];
        for (TapeType type : values()) {
            byTag[type.tag] = type;
        }
        return byTag;
    }

    /**
     * Look up the {@link TapeType} whose tag matches the given 8-bit value.
     *
     * @param tag the 8-bit character tag
     * @return the matching {@link TapeType}, or {@code null} if no type carries that tag
     */
    public static TapeType fromTag(int tag) {
        // Unsigned shift: only an exact 8-bit tag may match, so a corrupt high bit yields null
        // rather than aliasing onto the constant that owns the low byte.
        return (tag >>> 8) == 0 ? BY_TAG[tag] : null;
    }
}