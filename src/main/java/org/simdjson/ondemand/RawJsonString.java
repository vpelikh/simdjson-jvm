package org.simdjson.ondemand;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorOperators;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;

/**
 * A string escaped per JSON rules, terminated with a quote ({@code "}).
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::raw_json_string}
 * ({@code generic/ondemand/raw_json_string.h}, {@code raw_json_string-inl.h}). It holds a
 * view into a JSON document just after the opening quote of a string, and deliberately has
 * little functionality: you can compare it with an unescaped string (byte-by-byte, no
 * unescaping), but for real unescaping you unescape it via the parser's string buffer.
 *
 * <p>The instance stays valid only while the underlying JSON is alive.
 */
public final class RawJsonString {

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** The JSON buffer. */
    private MemorySegment buf;

    /** Byte offset just after the opening quote. */
    private long offset;

    /**
     * Create a new invalid raw JSON string.
     */
    public RawJsonString() {
        this.buf = null;
        this.offset = 0;
    }

    /**
     * Create a raw JSON string pointed at the given location in the JSON.
     *
     * @param buf the JSON buffer
     * @param offset the byte offset just after the opening quote
     */
    RawJsonString(MemorySegment buf, long offset) {
        this.buf = buf;
        this.offset = offset;
    }

    /** The JSON buffer. For internal use. */
    MemorySegment buf() {
        return buf;
    }

    /** The byte offset just after the opening quote. For internal use. */
    long offset() {
        return offset;
    }

    /** Whether the inner pointer is non-null and thus usable. */
    boolean alive() {
        return buf != null;
    }

    /**
     * The character at index {@code i} (unchecked). For a zero-length string, index 0 is the
     * final quote.
     *
     * @param i the byte index
     * @return the byte value at that index
     */
    public byte charAt(int i) {
        return buf.get(BYTE, offset + i);
    }

    /**
     * Whether {@code target} ends with an odd number of backslashes. The last one then escapes
     * the quote that follows the matching bytes in the raw string, so that quote does not end
     * the string, and no key can match such a target.
     *
     * <p>Port of the C++ {@code raw_json_string::ends_with_unpaired_backslash}
     * ({@code generic/ondemand/raw_json_string-inl.h}).
     *
     * @param target the bytes to inspect
     * @return whether the trailing run of backslashes has odd length
     */
    private static boolean endsWithUnpairedBackslash(byte[] target) {
        int count = 0;
        while (count < target.length && target[target.length - 1 - count] == '\\') {
            count++;
        }
        return (count & 1) == 1;
    }

    /**
     * Compare this instance byte-by-byte (no escaping) with {@code target}, returning
     * {@code true} if they are equal on the first {@code target.length()} bytes and this
     * instance has a quote at index {@code target.length()}. Never reads more than
     * {@code length + 1} bytes of this string, and returns {@code false} if it is shorter
     * than {@code target}. A target ending with an unpaired backslash never matches: its last
     * backslash would escape the very quote that terminates the stored key (see
     * {@code {"\"admin":...}}), so that quote does not end the string.
     *
     * @param target the bytes to compare
     * @return whether they are equal
     */
    public boolean unsafeIsEqual(byte[] target) {
        int len = target.length;
        // Verify the string is long enough: there must be a quote at index len.
        if (buf.get(BYTE, offset + len) != '"') {
            return false;
        }
        int vlen = ByteVector.SPECIES_PREFERRED.length();
        int i = 0;
        for (; i + vlen <= len; i += vlen) {
            ByteVector a = ByteVector.fromMemorySegment(
                    ByteVector.SPECIES_PREFERRED, buf, offset + i, ByteOrder.nativeOrder());
            ByteVector b = ByteVector.fromArray(ByteVector.SPECIES_PREFERRED, target, i);
            if (!a.compare(VectorOperators.EQ, b).allTrue()) {
                return false;
            }
        }
        for (; i < len; i++) {
            if (buf.get(BYTE, offset + i) != target[i]) {
                return false;
            }
        }
                // Mirrors C++ raw_json_string::unsafe_is_equal: the byte-compare passed, so the quote at
        // index len would end the key — unless an odd trailing backslash run in the target makes
        // that quote escaped, in which case the key continues past it and cannot be equal.
        return !endsWithUnpairedBackslash(target);
    }

    /**
     * Compare this instance with a {@link String} target, byte-by-byte (UTF-8 encoded, no
     * escaping). The target must be free of unescaped quote characters to behave correctly,
     * per {@code raw_json_string::unsafe_is_equal}.
     *
     * @param target the string to compare
     * @return whether they are equal
     */
    public boolean unsafeIsEqual(String target) {
        return unsafeIsEqual(target.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Override
    public String toString() {
        if (!alive()) {
            return "null";
        }
        // Read until the closing quote.
        long p = offset;
        while (p < buf.byteSize() && buf.get(BYTE, p) != '"') {
            p++;
        }
        int len = (int) (p - offset);
        byte[] bytes = new byte[len];
        MemorySegment.copy(buf, BYTE, offset, bytes, 0, len);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Consume this string, making it unusable. */
    void consume() {
        buf = null;
    }
}