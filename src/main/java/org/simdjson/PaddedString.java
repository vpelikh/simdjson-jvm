package org.simdjson;

import org.simdjson.internal.PaddedBufferAllocator;
import org.simdjson.internal.SimdjsonConstants;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * A string buffer that allocates {@link SimdjsonConstants#SIMDJSON_PADDING}
 * extra bytes (64) beyond the JSON content, so SIMD parsers can safely read past
 * the end of the document (overshoot reads).
 *
 * <p>{@link #data()} returns the full buffer: the JSON content followed by
 * zero-filled padding. {@link #length()} is the length of the content, not
 * including padding.
 *
 * <p>Owns its backing buffer, a native {@link MemorySegment} of
 * {@code length + SIMDJSON_PADDING} bytes allocated in a confined {@link Arena}.
 * Port of the C++ {@code simdjson::padded_string} ({@code padded_string.h},
 * {@code padded_string-inl.h}): like the C++ destructor's {@code delete[]}, the
 * native memory is released by {@link #close()}. Use {@code try}-with-resources or
 * close the padded string when it is no longer needed.
 */
public final class PaddedString implements AutoCloseable {

    private final Arena arena;
    private final MemorySegment data;
    private final int length;

    /**
     * Create a padded string owning the given native buffer.
     *
     * @param arena the arena owning {@code data}; closed with this padded string
     * @param data the native buffer (already zero-padded)
     * @param length the content length, not including padding
     */
    PaddedString(Arena arena, MemorySegment data, int length) {
        this.arena = arena;
        this.data = data;
        this.length = length;
    }

    /**
     * Create a new, empty padded string.
     */
    public static PaddedString empty() {
        return of(new byte[0]);
    }

    /**
     * Create a new padded string by copying the given string, encoded as UTF-8.
     *
     * @param value the string to copy
     */
    public static PaddedString of(String value) {
        Objects.requireNonNull(value, "value");
        return of(value.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Create a new padded string by copying the given bytes.
     *
     * @param bytes the buffer to copy
     */
    public static PaddedString of(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        return of(bytes, bytes.length);
    }

    /**
     * Create a new padded string by copying the first {@code length} bytes of
     * the given buffer.
     *
     * @param bytes the buffer to copy
     * @param length the number of bytes to copy
     * @throws IndexOutOfBoundsException if {@code length} is negative or greater
     *         than {@code bytes.length}
     */
    public static PaddedString of(byte[] bytes, int length) {
        Objects.requireNonNull(bytes, "bytes");
        if (length < 0 || length > bytes.length) {
            throw new IndexOutOfBoundsException("length " + length + " out of bounds for byte[" + bytes.length + "]");
        }
        return of(bytes, 0, length);
    }

    /**
     * Create a new padded string by copying {@code length} bytes of
     * {@code bytes} starting at {@code offset}.
     *
     * @param bytes the buffer to copy from
     * @param offset the starting offset in {@code bytes}
     * @param length the number of bytes to copy
     * @throws IndexOutOfBoundsException if the range {@code [offset, offset + length)}
     *         is not contained within {@code bytes}
     */
    public static PaddedString of(byte[] bytes, int offset, int length) {
        Objects.requireNonNull(bytes, "bytes");
        if (offset < 0 || length < 0 || offset > bytes.length - length) {
            throw new IndexOutOfBoundsException(
                    "range [" + offset + ", " + (offset + length) + ") out of bounds for byte["
                            + bytes.length + "]");
        }
        checkLength(length);
        Arena arena = Arena.ofConfined();
        try {
            MemorySegment buffer = PaddedBufferAllocator.allocatePaddedBuffer(arena, length);
            if (buffer.byteSize() == 0 && length > 0) {
                throw new OutOfMemoryError("cannot allocate padded buffer of " + length + " bytes");
            }
            buffer.copyFrom(MemorySegment.ofArray(bytes).asSlice(offset, length));
            return new PaddedString(arena, buffer, length);
        } catch (RuntimeException | Error e) {
            arena.close();
            throw e;
        }
    }

    /**
     * Create a new padded string by reading all bytes from the given stream.
     *
     * @param in the stream to read
     * @throws IOException if an I/O error occurs
     */
    public static PaddedString of(InputStream in) throws IOException {
        Objects.requireNonNull(in, "in");
        return of(in.readAllBytes());
    }

    /**
     * Load this padded string from a file. Port of
     * {@code padded_string::load(std::string_view)}, which reports {@link ErrorCode#IO_ERROR}
     * on failure.
     *
     * @param path the path to the file
     * @return the file content
     * @throws SimdjsonError with {@link ErrorCode#IO_ERROR} if the file cannot be read
     */
    public static PaddedString load(Path path) {
        Objects.requireNonNull(path, "path");
        try {
            return of(Files.readAllBytes(path));
        } catch (IOException e) {
            throw new SimdjsonError(ErrorCode.IO_ERROR);
        }
    }

    /**
     * Load this padded string from a file. Port of
     * {@code padded_string::load(std::string_view)}.
     *
     * @param path the path to the file
     * @return the file content
     * @throws SimdjsonError with {@link ErrorCode#IO_ERROR} if the file cannot be read
     */
    public static PaddedString load(String path) {
        Objects.requireNonNull(path, "path");
        return load(Path.of(path));
    }

    private static void checkLength(int length) {
        if (length < 0) {
            throw new IllegalArgumentException("length must be non-negative, got " + length);
        }
        if (length > Integer.MAX_VALUE - SimdjsonConstants.SIMDJSON_PADDING) {
            throw new IllegalArgumentException("length too large to pad: " + length);
        }
    }

    /**
     * The full buffer: JSON content followed by {@code SIMDJSON_PADDING} zero bytes.
     * Safe to read up to {@link #capacity()} (i.e. {@code length() +
     * SIMDJSON_PADDING}).
     *
     * @throws IllegalStateException if the padded string has been {@linkplain #close() closed}
     */
    public MemorySegment data() {
        return data;
    }

    /**
     * The length of the string, not including padding.
     */
    public int length() {
        return length;
    }

    /**
     * The length of the string, not including padding.
     */
    public int size() {
        return length;
    }

    /**
     * The number of allocated bytes, including padding.
     */
    public int capacity() {
        return (int) data.byteSize();
    }

    /**
     * The byte at {@code index} within the content (indexes 0..{@code length()}).
     */
    public byte get(int index) {
        return data.get(ValueLayout.JAVA_BYTE, index);
    }

    /**
     * Create a {@link PaddedStringView} over this padded string. Port of the C++
     * {@code padded_string::operator padded_string_view()}.
     *
     * @return a view over this buffer with the same length and capacity. The view is
     *         valid only while this padded string is not {@linkplain #close() closed}.
     */
    public PaddedStringView view() {
        return new PaddedStringView(data, 0, length, (int) data.byteSize());
    }

    /**
     * A copy of the JSON content only, without padding.
     */
    public byte[] toByteArray() {
        byte[] out = new byte[length];
        MemorySegment.copy(data, ValueLayout.JAVA_BYTE, 0L, out, 0, length);
        return out;
    }

    /**
     * The JSON content as a UTF-8 string.
     */
    public String asString() {
        return new String(toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * Release the native buffer, mirroring the C++ destructor's {@code delete[]}.
     * After this the padded string must not be used.
     */
    @Override
    public void close() {
        arena.close();
    }

    @Override
    public String toString() {
        return asString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PaddedString that)) {
            return false;
        }
        if (length != that.length) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            if (this.data.get(ValueLayout.JAVA_BYTE, i) != that.data.get(ValueLayout.JAVA_BYTE, i)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int result = 1;
        for (int i = 0; i < length; i++) {
            result = 31 * result + data.get(ValueLayout.JAVA_BYTE, i);
        }
        return result;
    }
}