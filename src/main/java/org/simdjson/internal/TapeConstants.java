package org.simdjson.internal;

/**
 * Bit-mask constants used to interpret individual 64-bit tape entries.
 *
 * <p>1:1 port of the C++ {@code tape_ref-inl.h} constants:
 * <ul>
 *   <li>{@code JSON_VALUE_MASK = 0x00FFFFFFFFFFFFFF}: the 56-bit payload of a tape entry
 *       (the top byte is the {@link TapeType} tag);</li>
 *   <li>{@code JSON_COUNT_MASK = 0xFFFFFF}: the saturated element count stored in the upper
 *       24 bits of a start-container tape entry.</li>
 * </ul>
 */
public final class TapeConstants {

    /** The 56-bit mask that extracts the payload of a tape entry (all but the type tag). */
    public static final long JSON_VALUE_MASK = 0x00FFFFFFFFFFFFFFL;

    /** The 24-bit mask that extracts the saturated count from an array/object start entry. */
    public static final long JSON_COUNT_MASK = 0xFFFFFFL;

    private TapeConstants() {
        // no instantiation
    }
}