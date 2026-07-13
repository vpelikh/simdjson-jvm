package org.simdjson.generic;

import org.simdjson.internal.JsonCharUtilsTables;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Validates atomic JSON values: {@code true}, {@code false}, {@code null}.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::atomparsing}
 * ({@code simdjson/generic/atomparsing.h}). A value is valid only if its bytes match the atom and
 * the following byte is a structural character or whitespace (so {@code truex} is rejected).
 */
public final class AtomParsing {

    private AtomParsing() {
        // static utility
    }

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** Little-endian {@code uint32} of {@code "true"}, the value {@code string_to_uint32("true")}. */
    private static final int ATOM_TRUE = 0x65757274;
    /** Little-endian {@code uint32} of {@code "alse"} (the tail of "false"), at {@code src+1}. */
    private static final int ATOM_ALSE = 0x65736c61;
    /** Little-endian {@code uint32} of {@code "null"}. */
    private static final int ATOM_NULL = 0x6c6c756e;

    /** Read 4 bytes at {@code src+off} as a native-endian {@code uint32} ({@code memcpy}). */
    private static int stringToUint32(MemorySegment src, long off) {
        // One unaligned native-endian 4-byte load, replicating C++ string_to_uint32's memcpy
        // (compiled to a single unaligned 32-bit load; see the note in atomparsing.h). The
        // unaligned layout permits non-4-aligned offsets, and the native byte order matches the
        // atom constants below on little-endian hosts, exactly as C++ memcpy does.
        return src.get(ValueLayout.JAVA_INT_UNALIGNED, off);
    }

    /** Return 0 if the 4 bytes at {@code src+off} equal the little-endian {@code atom}, else nonzero. */
    private static int str4Ncmp(MemorySegment src, long off, int atom) {
        return stringToUint32(src, off) ^ atom;
    }

    private static int ubyte(MemorySegment s, long off) {
        return s.get(BYTE, off) & 0xff;
    }

    /** Check {@code "true"} at {@code src}; the 5th byte must be structural or whitespace. */
    public static boolean isValidTrueAtom(MemorySegment src, long off) {
        return (str4Ncmp(src, off, ATOM_TRUE)
                | (JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(src, off + 4)] ? 1 : 0)) == 0;
    }

    /** Check {@code "false"} (bytes "alse" at {@code src+1}); the byte after must be structural/space. */
    public static boolean isValidFalseAtom(MemorySegment src, long off) {
        return (str4Ncmp(src, off + 1, ATOM_ALSE)
                | (JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(src, off + 5)] ? 1 : 0)) == 0;
    }

    /** Check {@code "null"} at {@code src}; the 5th byte must be structural or whitespace. */
    public static boolean isValidNullAtom(MemorySegment src, long off) {
        return (str4Ncmp(src, off, ATOM_NULL)
                | (JsonCharUtilsTables.structural_or_whitespace_negated[ubyte(src, off + 4)] ? 1 : 0)) == 0;
    }

    /**
     * Length-aware variant of {@link #isValidTrueAtom(MemorySegment, long)}. If the token is
     * at the very end of the buffer ({@code len <= 4}) the trailing byte is not read, exactly
     * matching C++ {@code is_valid_true_atom(src, len)}. Used for root primitives, whose
     * trailing byte may be padding (not necessarily whitespace).
     *
     * @param src the source buffer
     * @param off offset of the atom
     * @param len the remaining length from {@code off} (i.e. {@code iter.remaining_len()})
     * @return {@code true} if the atom is valid
     */
    public static boolean isValidTrueAtom(MemorySegment src, long off, long len) {
        if (len > 4) {
            return isValidTrueAtom(src, off);
        }
        return len == 4 && str4Ncmp(src, off, ATOM_TRUE) == 0;
    }

    /** Length-aware variant of {@link #isValidFalseAtom(MemorySegment, long)}. */
    public static boolean isValidFalseAtom(MemorySegment src, long off, long len) {
        if (len > 5) {
            return isValidFalseAtom(src, off);
        }
        return len == 5 && str4Ncmp(src, off + 1, ATOM_ALSE) == 0;
    }

    /** Length-aware variant of {@link #isValidNullAtom(MemorySegment, long)}. */
    public static boolean isValidNullAtom(MemorySegment src, long off, long len) {
        if (len > 4) {
            return isValidNullAtom(src, off);
        }
        return len == 4 && str4Ncmp(src, off, ATOM_NULL) == 0;
    }
}