package org.simdjson;

import org.simdjson.internal.PaddedBufferAllocator;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/**
 * Builder for constructing {@link PaddedString} incrementally. Port of the C++
 * {@code simdjson::padded_string_builder} ({@code padded_string.h},
 * {@code padded_string-inl.h}).
 *
 * <p>The builder owns a confined {@link Arena}'s native {@link MemorySegment} of
 * {@code capacity + SIMDJSON_PADDING} bytes and grows it exponentially (x2 below
 * 4096, x1.5 above), exactly as the C++ {@code reserve}. {@link #build()} returns
 * a copy; {@link #convert()} transfers ownership without copying (like the C++
 * move-into-{@code padded_string}). The builder's native memory is released by
 * {@link #close()}.
 */
public final class PaddedStringBuilder implements AutoCloseable {

    private Arena arena;
    private int size;
    private int capacity;
    private MemorySegment data;

    /**
     * Create a new, empty padded string builder owning a confined arena.
     */
    public PaddedStringBuilder() {
        this.arena = Arena.ofConfined();
    }

    /**
     * Create a new padded string builder with the given initial capacity.
     *
     * @param capacity the initial capacity in bytes
     */
    public PaddedStringBuilder(int capacity) {
        this.arena = Arena.ofConfined();
        if (capacity > 0) {
            data = PaddedBufferAllocator.allocatePaddedBuffer(arena, capacity);
            if (data.byteSize() > 0) {
                this.capacity = capacity;
            }
        }
    }

    /**
     * Append data to the builder.
     *
     * @param newData the buffer to append
     * @param length the number of bytes to append
     * @return {@code true} if the append succeeded, {@code false} on allocation
     *         failure
     */
    public boolean append(byte[] newData, int length) {
        Objects.requireNonNull(newData, "newData");
        if (length == 0) {
            return true;
        }
        if (length > newData.length) {
            throw new IndexOutOfBoundsException("length " + length + " exceeds buffer " + newData.length);
        }
        if (!reserve(length)) {
            return false;
        }
        data.asSlice(size).copyFrom(MemorySegment.ofArray(newData).asSlice(0, length));
        size += length;
        return true;
    }

    /**
     * Append a {@link PaddedString}'s content to the builder.
     *
     * @param sv the padded string view whose content is appended
     * @return whether the append succeeded
     */
    public boolean append(PaddedStringView sv) {
        return append(toBytes(sv), (int) sv.length());
    }

    private static byte[] toBytes(PaddedStringView sv) {
        return sv.toByteArray();
    }

    /**
     * The current length of the built string.
     */
    public int length() {
        return size;
    }

    /**
     * The current capacity (excluding padding).
     */
    public int capacity() {
        return capacity;
    }

    /**
     * Build a {@link PaddedString} from the current content. The builder's content
     * is not modified. To avoid the copy, use {@link #convert()}.
     *
     * @return a padded string containing a copy of the built content
     */
    public PaddedString build() {
        if (size == 0) {
            return PaddedString.empty();
        }
        byte[] bytes = new byte[size];
        MemorySegment.copy(data, ValueLayout.JAVA_BYTE, 0L, bytes, 0, size);
        return PaddedString.of(bytes);
    }

    /**
     * Convert the current content into a {@link PaddedString}, transferring the
     * builder's buffer and arena ownership. The builder's content is emptied and
     * its capacity is lost; the returned padded string owns the arena.
     *
     * @return a padded string containing the built content
     */
    public PaddedString convert() {
        if (size == 0) {
            capacity = 0;
            data = MemorySegment.NULL;
            return PaddedString.empty();
        }
        PaddedString result = new PaddedString(arena, data, size);
        // Transfer arena ownership to the result; the builder must no longer close it.
        arena = null;
        data = MemorySegment.NULL;
        size = 0;
        capacity = 0;
        return result;
    }

    /**
     * Release the builder's native buffer. After this the builder must not be used.
     * A no-op if {@link #convert()} already transferred ownership.
     */
    @Override
    public void close() {
        if (arena != null) {
            arena.close();
        }
    }

    private boolean reserve(int additional) {
        if (additional + (long) size < size) {
            return false; // overflow: cannot satisfy request
        }
        int needed = size + additional;
        if (needed <= capacity) {
            return true;
        }
        int newCapacity = needed;
        // Grow exponentially to avoid repeated allocations (mirrors C++ reserve).
        if (newCapacity < 4096) {
            newCapacity *= 2;
        } else if (newCapacity + newCapacity / 2 > newCapacity) {
            newCapacity += newCapacity / 2;
        }
        MemorySegment newData = PaddedBufferAllocator.allocatePaddedBuffer(arena, newCapacity);
        if (newData.byteSize() == 0) {
            return false; // allocation failure
        }
        if (size > 0) {
            newData.copyFrom(data.asSlice(0, size));
        }
        data = newData;
        capacity = newCapacity;
        return true;
    }
}