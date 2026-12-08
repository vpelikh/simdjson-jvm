package org.simdjson.internal;

import org.simdjson.dom.Document;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;

/**
 * A reference to an element on the tape. Internal only.
 *
 * <p>1:1 port of the C++ {@code simdjson::internal::tape_ref}
 * ({@code include/simdjson/internal/tape_ref.h} and {@code tape_ref-inl.h}). It pairs a
 * {@link Document} with the index of a single 64-bit tape entry, and provides the low-level
 * accessors (type, payload, after-element index, string-buffer reads) that the public DOM
 * types ({@code org.simdjson.dom}) are built on.
 */
public record TapeRef(Document doc, long jsonIndex) {

    // ---------------------------------------------------------------------------------------------
    // Static, allocation-free tape primitives.
    //
    // The instance accessors below are thin views over these, so the tape layout rules live in
    // exactly one place. Callers that walk the tape *structurally* — see org.simdjson.dom.DomCursor —
    // use these directly: building a TapeRef per visited node would allocate on every step of a
    // traversal, which is precisely what the cursor exists to avoid.
    // ---------------------------------------------------------------------------------------------

    /**
     * The raw 64-bit entry at {@code slot}.
     *
     * @param tape the document's tape segment
     * @param slot the tape index
     * @return the entry word
     */
    public static long entryAt(MemorySegment tape, long slot) {
        return tape.get(ValueLayout.JAVA_LONG, slot * 8);
    }

    /**
     * The type tag of the entry at {@code slot}.
     *
     * @param tape the document's tape segment
     * @param slot the tape index
     * @return the entry's tape type
     */
    public static TapeType typeAt(MemorySegment tape, long slot) {
        return TapeType.fromTag((int) (entryAt(tape, slot) >>> 56));
    }

    /**
     * The 56-bit payload of the entry at {@code slot}.
     *
     * @param tape the document's tape segment
     * @param slot the tape index
     * @return the payload word
     */
    public static long valueAt(MemorySegment tape, long slot) {
        return entryAt(tape, slot) & TapeConstants.JSON_VALUE_MASK;
    }

    /**
     * The slot of the closing entry of the container opened at {@code slot} (its payload).
     *
     * @param tape the document's tape segment
     * @param slot the tape index of a {@code START_ARRAY}/{@code START_OBJECT} entry
     * @return the matching close slot
     */
    public static int matchingBraceAt(MemorySegment tape, long slot) {
        return (int) valueAt(tape, slot);
    }

    /**
     * The saturated child count stored in the upper 24 bits of the entry at {@code slot}.
     *
     * @param tape the document's tape segment
     * @param slot the tape index of a container opener
     * @return the child count, capped at {@code 0xFFFFFF}
     */
    public static int scopeCountAt(MemorySegment tape, long slot) {
        return (int) ((entryAt(tape, slot) >>> 32) & TapeConstants.JSON_COUNT_MASK);
    }

    /**
     * The slot just past the element whose header sits at {@code slot}, following the C++ switch:
     * containers jump straight to their closer, exact numerics carry a second slot.
     *
     * @param tape the document's tape segment
     * @param slot the tape index of the element header
     * @return the slot of the following element
     */
    public static long afterElementAt(MemorySegment tape, long slot) {
        return switch (typeAt(tape, slot)) {
            case START_ARRAY, START_OBJECT -> matchingBraceAt(tape, slot);
            case UINT64, INT64, DOUBLE -> slot + 2;
            default -> slot + 1;
        };
    }

    /**
     * Whether this reference points at index 1, the tape's document root slot.
     *
     * @return {@code true} if this is the root element
     */
    public boolean isDocumentRoot() {
        return jsonIndex == 1;
    }

    /**
     * Whether this reference is ready to be accessed (the document is non-null).
     *
     * @return {@code true} if the document is set
     */
    public boolean usable() {
        return doc != null;
    }

    /** {@code uint64_t(tape_type::DOUBLE) << 56}. */
    private static final long TAPE_DOUBLE = ((long) TapeType.DOUBLE.tag()) << 56;
    /** {@code uint64_t(tape_type::INT64) << 56}. */
    private static final long TAPE_INT64 = ((long) TapeType.INT64.tag()) << 56;
    /** {@code uint64_t(tape_type::UINT64) << 56}. */
    private static final long TAPE_UINT64 = ((long) TapeType.UINT64.tag()) << 56;
    /** {@code uint64_t(tape_type::FALSE_VALUE) << 56}. */
    private static final long TAPE_FALSE = ((long) TapeType.FALSE_VALUE.tag()) << 56;
    /** {@code uint64_t(tape_type::TRUE_VALUE) << 56}. */
    private static final long TAPE_TRUE = ((long) TapeType.TRUE_VALUE.tag()) << 56;
    /** {@code uint64_t(tape_type::NULL_VALUE) << 56}. */
    private static final long TAPE_NULL = ((long) TapeType.NULL_VALUE.tag()) << 56;

    private long tapeEntry() {
        return doc.tape().get(ValueLayout.JAVA_LONG, jsonIndex * 8);
    }

    /**
     * The raw 64-bit tape entry at the given index of this reference's document.
     *
     * @param idx the tape index
     * @return the raw entry word
     */
    public long entry(long idx) {
        return doc.tape().get(ValueLayout.JAVA_LONG, idx * 8);
    }

    private long entryAt(long idx) {
        return doc.tape().get(ValueLayout.JAVA_LONG, idx * 8);
    }

    /**
     * The tag byte of the referenced tape entry, converted to a {@link TapeType}.
     *
     * @return the tape type
     */
    public TapeType tapeRefType() {
        return typeAt(doc.tape(), jsonIndex);
    }

    /**
     * The payload of the referenced tape entry (the low 56 bits).
     *
     * @return the payload
     */
    public long tapeValue() {
        return valueAt(doc.tape(), jsonIndex);
    }

    /**
     * The index of the entry just past the value referenced by this element, following the C++ switch.
     *
     * @return the next tape index
     */
    public long afterElement() {
        return afterElementAt(doc.tape(), jsonIndex);
    }

    /**
     * Whether the referenced entry is a double (top-byte word comparison).
     */
    public boolean isDouble() {
        return tapeEntry() == TAPE_DOUBLE;
    }

    /**
     * Whether the referenced entry is a signed 64-bit integer (top-byte word comparison).
     */
    public boolean isInt64() {
        return tapeEntry() == TAPE_INT64;
    }

    /**
     * Whether the referenced entry is an unsigned 64-bit integer (top-byte word comparison).
     */
    public boolean isUint64() {
        return tapeEntry() == TAPE_UINT64;
    }

    /**
     * Whether the referenced entry is the {@code false} boolean.
     */
    public boolean isFalse() {
        return tapeEntry() == TAPE_FALSE;
    }

    /**
     * Whether the referenced entry is the {@code true} boolean.
     */
    public boolean isTrue() {
        return tapeEntry() == TAPE_TRUE;
    }

    /**
     * Whether the referenced entry is the {@code null} literal.
     *
     * <p>Named differently from {@code isNull} to avoid a clash with the DOM-level
     * null check.
     */
    public boolean isNullOnTape() {
        return isNullAt(doc.tape(), jsonIndex);
    }

    /**
     * Whether the entry at {@code slot} is the {@code null} literal, checked as the full tagged word
     * exactly as {@link #isNullOnTape()} does.
     *
     * @param tape the document's tape segment
     * @param slot the tape index
     * @return {@code true} if the entry is {@code null}
     */
    public static boolean isNullAt(MemorySegment tape, long slot) {
        return entryAt(tape, slot) == TAPE_NULL;
    }

    /**
     * The tape index of the matching close of an array/object scope (the payload).
     */
    public int matchingBraceIndex() {
        return matchingBraceAt(doc.tape(), jsonIndex);
    }

    private static boolean isExactNumeric(TapeRef ref) {
        return ref.isInt64() || ref.isUint64() || ref.isDouble();
    }

    /**
     * The index of the element boundary preceding this reference within the array whose opening
     * tag is at {@code arrayStart}, or {@code arrayStart} itself.
     *
     * <p>Port of {@code tape_ref::before_element}: walks backward over the tape to the start of the
     * previous sibling, resolving the numeric-payload ambiguity (an 8-byte number payload may have
     * any bit pattern, including a valid type tag) by pairing the payload and its header.
     *
     * @param arrayStart the tape index of the enclosing array's {@code [} entry
     * @return the tape index of the preceding element, or {@code arrayStart} if none
     */
    public long beforeElement(long arrayStart) {
        TapeRef previous = new TapeRef(doc, jsonIndex - 1);
        if (previous.jsonIndex == arrayStart) {
            return arrayStart;
        }
        // An exact numeric marker cannot end an element unless it is itself the payload of a
        // number; in that case its header is immediately before it.
        if (isExactNumeric(previous)) {
            return previous.jsonIndex - 1;
        }
        TapeRef probe = new TapeRef(doc, previous.jsonIndex - 1);

        TapeType type = previous.tapeRefType();
        if (type == TapeType.END_ARRAY || type == TapeType.END_OBJECT) {
            long start = previous.matchingBraceIndex();
            if (start > arrayStart && start < previous.jsonIndex) {
                TapeRef opening = new TapeRef(doc, start);
                TapeType expected = type == TapeType.END_ARRAY ? TapeType.START_ARRAY : TapeType.START_OBJECT;
                if (opening.tapeRefType() == expected
                        && opening.matchingBraceIndex() == previous.jsonIndex + 1) {
                    TapeRef beforeOpening = new TapeRef(doc, start - 1);
                    while (isExactNumeric(beforeOpening) && isExactNumeric(probe)) {
                        beforeOpening = new TapeRef(doc, beforeOpening.jsonIndex - 1);
                        probe = new TapeRef(doc, probe.jsonIndex - 1);
                    }
                    if (!isExactNumeric(beforeOpening)
                            && (start - beforeOpening.jsonIndex) % 2 == 1) {
                        return start;
                    }
                }
            }
        }

        // Numeric payloads can have ANY bit pattern, including another type's tag. A run of exact
        // numeric markers starts with a header, then alternates between payload and header. An odd
        // run before this word makes it a payload.
        while (isExactNumeric(probe)) {
            probe = new TapeRef(doc, probe.jsonIndex - 1);
        }
        if ((previous.jsonIndex - probe.jsonIndex) % 2 == 0) {
            return previous.jsonIndex - 1;
        }

        // Once distinguished from numeric payloads, closing container tags link directly back to
        // their opening tags.
        switch (previous.tapeRefType()) {
            case END_ARRAY:
            case END_OBJECT:
                return previous.matchingBraceIndex();
            default:
                return previous.jsonIndex;
        }
    }

    /**
     * The saturated element count stored in the upper 24 bits of a start-container entry.
     */
    public int scopeCount() {
        return scopeCountAt(doc.tape(), jsonIndex);
    }

    /** Read the 64-bit value stored one entry past this one (used for int64/uint64/double payloads). */
    private long nextTapeLong() {
        return entryAt(jsonIndex + 1);
    }

    /**
     * Read the value stored in the entry immediately after this one as a double.
     *
     * @return the payload double
     */
    public double nextDouble() {
        return Double.longBitsToDouble(nextTapeLong());
    }

    /**
     * Read the value stored in the entry immediately after this one as a signed 64-bit integer.
     *
     * @return the payload integer
     */
    public long nextLong() {
        return nextTapeLong();
    }

    /**
     * The byte length of the string (or big integer) referenced by this entry, read from the
     * string buffer's 4-byte little-endian length prefix.
     *
     * @return the string length in bytes
     */
    public int getStringLength() {
        long stringBufIndex = tapeValue();
        return doc.stringBuf().get(ValueLayout.JAVA_INT_UNALIGNED, stringBufIndex);
    }

    /**
     * The byte offset in the string buffer where the string (or big integer) content starts.
     *
     * @return the offset just past the 4-byte length prefix
     */
    public long getCStrOffset() {
        return tapeValue() + 4;
    }

    /**
     * The unescaped string (or big integer) content referenced by this entry.
     *
     * @return the string view
     */
    public String getString() {
        int len = getStringLength();
        long start = getCStrOffset();
        byte[] bytes = new byte[len];
        MemorySegment sb = doc.stringBuf();
        MemorySegment.copy(sb, ValueLayout.JAVA_BYTE, start, bytes, 0, len);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Whether the string referenced by this entry equals {@code other}, comparing the raw
     * bytes in the string buffer directly (no {@code byte[]}/{@code String} allocation).
     *
     * <p>Faithful port of C++ {@code key_value_pair::key_equals}: {@code memcmp} of the
     * tape's key bytes against the caller's bytes. {@code other} must be UTF-8 encoded by
     * the caller.
     *
     * @param other the probe key bytes
     * @return {@code true} if the payload bytes equal {@code other}
     */
    public boolean keyEquals(byte[] other) {
        int len = other.length;
        if (getStringLength() != len) {
            return false;
        }
        MemorySegment sb = doc.stringBuf();
        long start = getCStrOffset();
        int vlen = ByteVector.SPECIES_PREFERRED.length();
        int i = 0;
        for (; i + vlen <= len; i += vlen) {
            ByteVector a = ByteVector.fromMemorySegment(
                    ByteVector.SPECIES_PREFERRED, sb, start + i, ByteOrder.nativeOrder());
            ByteVector b = ByteVector.fromArray(ByteVector.SPECIES_PREFERRED, other, i);
            if (!a.compare(VectorOperators.EQ, b).allTrue()) {
                return false;
            }
        }
        for (; i < len; i++) {
            if (sb.get(ValueLayout.JAVA_BYTE, start + i) != other[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the string referenced by this entry equals {@code other} case-insensitively
     * for ASCII letters, mirroring C++ {@code key_value_pair::key_equals_case_insensitive}
     * ({@code simdjson_strncasecmp}). Non-ASCII bytes compare exactly.
     *
     * @param other the probe key bytes
     * @return {@code true} if the payload bytes equal {@code other} ignoring ASCII case
     */
    public boolean keyEqualsIgnoreCaseAscii(byte[] other) {
        int len = other.length;
        if (getStringLength() != len) {
            return false;
        }
        MemorySegment sb = doc.stringBuf();
        long start = getCStrOffset();
        int vlen = ByteVector.SPECIES_PREFERRED.length();
        int i = 0;
        for (; i + vlen <= len; i += vlen) {
            ByteVector a = ByteVector.fromMemorySegment(
                    ByteVector.SPECIES_PREFERRED, sb, start + i, ByteOrder.nativeOrder());
            ByteVector b = ByteVector.fromArray(ByteVector.SPECIES_PREFERRED, other, i);
            if (!asciiFoldEquals(a, b).allTrue()) {
                return false;
            }
        }
        for (; i < len; i++) {
            byte a = sb.get(ValueLayout.JAVA_BYTE, start + i);
            byte c = other[i];
            if (!foldedEqual(a, c)) {
                return false;
            }
        }
        return true;
    }

    /**
     * SIMD ASCII-aware case-insensitive equality mask: lane true when {@code a} and
     * {@code b} are equal, or differ only by the ASCII case bit and are both letters,
     * mirroring {@code strncasecmp}. Non-ASCII bytes compare exactly (they are not folded).
     */
    private static VectorMask<Byte> asciiFoldEquals(ByteVector a, ByteVector b) {
        // Exact-equality lanes. Non-letters and non-ASCII pass only when exactly equal.
        VectorMask<Byte> exact = a.compare(VectorOperators.EQ, b);
        // Fold the ASCII case bit (| 0x20); then the high bit is still set for >= 0x80.
        // A lane is a genuine ASCII-letter fold only when both folded values are 'a'..'z'.
        ByteVector fa = a.lanewise(VectorOperators.OR, (byte) 0x20);
        ByteVector fb = b.lanewise(VectorOperators.OR, (byte) 0x20);
        VectorMask<Byte> foldEqual = fa.compare(VectorOperators.EQ, fb);
        VectorMask<Byte> letters = fa.compare(VectorOperators.GE, (byte) 'a')
                .and(fa.compare(VectorOperators.LE, (byte) 'z'));
        // Non-ASCII (high-bit-set) values never pass the letter guard, and never become
        // equal to a different value via OR 0x20 unless they are letters.
        return exact.or(foldEqual.and(letters));
    }

    /** Scalar tail of {@link #asciiFoldEquals}: ASCII-letter case-insensitive byte equality. */
    private static boolean foldedEqual(byte a, byte c) {
        if (a == c) {
            return true;
        }
        byte fa = (byte) (a | 0x20);
        byte fc = (byte) (c | 0x20);
        return fa == fc && (fa >= 'a' && fa <= 'z');
    }
}