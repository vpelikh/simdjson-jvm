package org.simdjson.fuzz;

import java.util.ArrayList;
import java.util.List;

/**
 * Port of the C++ {@code fuzz/FuzzUtils.h} helpers to Java.
 *
 * <p>The C++ fuzz targets consume a single {@code const uint8_t* Data} buffer and pull values out
 * of it with {@code FuzzData::getInt/get/get_stringview}. The magic {@code "\n~~\n"} separator
 * splits fuzz input into multiple strings (see
 * <a href="https://github.com/google/fuzzing/blob/master/docs/split-inputs.md">fuzzing split
 * inputs</a>); inputs missing the separator yield a single string, so corpus entries from other
 * fuzzers remain usable.
 *
 * <p>"Strings" are exposed as raw {@code byte[]} rather than {@link String}, matching the C++
 * {@code std::string_view} (a view over arbitrary bytes). This matters for a JSON fuzzer: a
 * {@code String} round-trip would replace invalid UTF-8, hiding exactly the byte patterns the
 * targets are meant to explore.
 *
 * <p>Unlike the C++ version (which signals exhaustion by nulling its data pointer), this Java port
 * tracks the read cursor and returns defaults when exhausted, keeping the targets total.
 */
public final class FuzzData {

    /** The four-byte human-readable separator used to split a fuzz input into strings. */
    public static final byte[] SEPARATOR = {'\n', '~', '~', '\n'};

    private final byte[] data;
    private int pos;

    public FuzzData(byte[] data) {
        this.data = data;
        this.pos = 0;
    }

    /** Number of bytes still unread. */
    public int remaining() {
        return data.length - pos;
    }

    /** Consume {@code n} raw bytes, zero-filling if fewer remain (mirrors the C++ null signal). */
    public byte[] get(int n) {
        if (n <= 0) {
            return new byte[0];
        }
        byte[] out = new byte[n];
        if (remaining() < n) {
            pos = data.length;
            return out;
        }
        System.arraycopy(data, pos, out, 0, n);
        pos += n;
        return out;
    }

    /** An unsigned byte, or 0 when exhausted. */
    public int getUint8() {
        return remaining() < 1 ? 0 : (data[pos++] & 0xFF);
    }

    /** An unsigned little-endian 16-bit value, or 0 when exhausted. */
    public int getUint16() {
        byte[] b = get(2);
        return (b[0] & 0xFF) | ((b[1] & 0xFF) << 8);
    }

    /** An unsigned little-endian 32-bit value, or 0 when exhausted. */
    public long getUint32() {
        byte[] b = get(4);
        return (long) (b[0] & 0xFF)
                | ((long) (b[1] & 0xFF) << 8)
                | ((long) (b[2] & 0xFF) << 16)
                | ((long) (b[3] & 0xFF) << 24);
    }

    /**
     * A little-endian 64-bit value (all 64 bits), or 0 when exhausted. Mirrors the C++
     * {@code get<size_t>()}/{@code get<uint64_t>()}, which reads {@code sizeof(T)} = 8 bytes via
     * {@code memcpy} (native little-endian order on the supported x86/arm64 hosts).
     */
    public long getUint64() {
        byte[] b = get(8);
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[i] & 0xFFL);
        }
        return v;
    }

    /**
     * An integer in the inclusive range {@code [min, max]}.
     *
     * <p>Mirrors {@code FuzzData::getInt<Min,Max>}: it consumes the smallest whole number of bytes
     * that covers the range and takes the remainder, accepting a slightly non-uniform distribution
     * to avoid over-consuming random data.
     */
    public int getInt(int min, int max) {
        if (min >= max) {
            throw new IllegalArgumentException("min must be < max");
        }
        int range = max - min + 1;
        long raw;
        if (range < 256) {
            raw = getUint8();
        } else if (range < 65536) {
            raw = getUint16();
        } else {
            raw = getUint32() & 0xFFFFFFFFL;
        }
        return min + Math.floorMod(raw, range); // raw is non-negative, so the result is in [min, max]
    }

    /** A byte-string of length in {@code [min, max]}, or empty when too little data remains. */
    public byte[] getStringView(int min, int max) {
        int len = getInt(min, max);
        if (len < remaining()) {
            byte[] out = new byte[len];
            System.arraycopy(data, pos, out, 0, len);
            pos += len;
            return out;
        }
        pos = data.length;
        return new byte[0];
    }

    /** The rest of the input as raw bytes, consuming everything. */
    public byte[] remainderAsBytes() {
        byte[] out = new byte[remaining()];
        System.arraycopy(data, pos, out, 0, out.length);
        pos = data.length;
        return out;
    }

    /**
     * Split the remainder of the input into byte-strings on the {@link #SEPARATOR}, consuming the
     * whole input.
     *
     * <p>Direct port of {@code splitIntoStrings()}: an empty remainder yields an empty list, and a
     * missing separator yields a single string holding the entire remainder.
     */
    public List<byte[]> splitIntoStrings() {
        if (remaining() == 0) {
            return new ArrayList<>();
        }
        List<byte[]> ret = split(data, pos, data.length);
        pos = data.length;
        return ret;
    }

    /** Split {@code input} into byte-strings on the {@link #SEPARATOR}. */
    public static List<byte[]> split(byte[] input) {
        return split(input, 0, input.length);
    }

    private static List<byte[]> split(byte[] input, int from, int to) {
        List<byte[]> ret = new ArrayList<>();
        int sepLen = SEPARATOR.length;
        int start = from;
        int i = from;
        while (i <= to - sepLen) {
            if (matchesAt(input, i)) {
                ret.add(slice(input, start, i));
                i += sepLen;
                start = i;
            } else {
                i++;
            }
        }
        ret.add(slice(input, start, to));
        return ret;
    }

    private static byte[] slice(byte[] input, int from, int to) {
        byte[] out = new byte[to - from];
        System.arraycopy(input, from, out, 0, out.length);
        return out;
    }

    private static boolean matchesAt(byte[] input, int index) {
        for (int j = 0; j < SEPARATOR.length; j++) {
            if (input[index + j] != SEPARATOR[j]) {
                return false;
            }
        }
        return true;
    }
}