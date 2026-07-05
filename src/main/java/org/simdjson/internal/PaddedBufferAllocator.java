package org.simdjson.internal;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

/**
 * Low-level helper allocating zero-padded native buffers used by the padded
 * string family. Port of the C++ {@code internal::allocate_padded_buffer}
 * ({@code padded_string-inl.h}).
 *
 * <p>The returned segment has {@code length + SIMDJSON_PADDING} bytes with the
 * trailing {@code SIMDJSON_PADDING} bytes zeroed, so SIMD parsers can safely read
 * past the logical end of the document. The buffer is allocated in the
 * caller-provided {@link Arena}, which the caller closes to release the memory
 * (mirroring the C++ {@code delete[]} in the owning type's destructor).
 */
public final class PaddedBufferAllocator {

    private PaddedBufferAllocator() {
        // no instantiation
    }

    /**
     * Allocate a zero-padded native buffer of {@code length + SIMDJSON_PADDING} bytes
     * within the given arena. Mirrors {@code allocate_padded_buffer}.
     *
     * <p>The caller owns the arena and is responsible for freeing the buffer by
     * calling {@link Arena#close()} on it, mirroring the C++ {@code delete[]} in
     * the owning type's destructor.
     *
     * @param arena the arena that owns the allocation
     * @param length the maximum size in bytes of the string (not including padding)
     * @return a zero-padded segment of {@code length + SIMDJSON_PADDING} bytes, or
     *         an empty segment on overflow / allocation failure
     */
    public static MemorySegment allocatePaddedBuffer(Arena arena, long length) {
        long totalPaddedLength = length + SimdjsonConstants.SIMDJSON_PADDING;
        if (totalPaddedLength < length) {
            // overflow
            return MemorySegment.NULL;
        }
        try {
            MemorySegment segment = arena.allocate(totalPaddedLength);
            segment.fill((byte) 0);
            return segment;
        } catch (OutOfMemoryError e) {
            return MemorySegment.NULL;
        }
    }
}