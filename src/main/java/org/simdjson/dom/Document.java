package org.simdjson.dom;

import org.simdjson.ErrorCode;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

/**
 * An in-memory parsed document: the raw output tape and its string buffer.
 *
 * <p>1:1 port of the C++ {@code simdjson::dom::document} ({@code dom/document.h}).
 * The class owns two native buffers allocated on a private arena:
 * <ul>
 *   <li>{@link #tape()}: the {@code uint64_t}[] structural tape produced by stage 2;</li>
 *   <li>{@link #stringBuf()}: the {@code uint8_t}[] holding string and big-integer
 *       contents (each entry is {@code [4-byte LE length][payload][null]}).</li>
 * </ul>
 *
 * <p>Like C++, the document is non-copyable and owns its buffers. Calling
 * {@link #allocate(long)} loses all previous data. {@link #close()} releases the
 * native buffers.
 */
public final class Document implements AutoCloseable {

    /** Structural tape values (each {@code uint64_t}: 8-bit tag in the top byte, 56-bit payload). */
    private MemorySegment tape;

    /** String values: {@code [4-byte LE length][payload][null]} entries. */
    private MemorySegment stringBuf;

    /** Owning the native segments above; created lazily. */
    private Arena arena;

    /** Capacity in bytes of input JSON this document can support ({@code allocated_capacity}). */
    private long allocatedCapacity;

    /**
     * Create a document container with zero capacity. The parser allocates capacity as needed.
     */
    public Document() {
    }

    /**
     * Allocate memory to support input JSON documents of up to {@code len} bytes.
     *
     * <p>Port of {@code document::allocate}. Passing zero clears all memory. The
     * allocation is strict: it can increase or lower the amount of allocated memory.
     *
     * @param len the capacity, in bytes of input JSON
     * @return {@link ErrorCode#SUCCESS} if allocation succeeded, otherwise
     *         {@link ErrorCode#CAPACITY} or {@link ErrorCode#MEMALLOC}
     */
    public ErrorCode allocate(long len) {
        if (len == 0) {
            releaseArena();
            allocatedCapacity = 0;
            return ErrorCode.SUCCESS;
        }
        if (len > SimdjsonConstants.SIMDJSON_MAXSIZE_BYTES) {
            return ErrorCode.CAPACITY;
        }
        // A pathological input like "[[[[..." would generate capacity tape elements, so
        // need a capacity of at least capacity + 1, but it is also possible to do worse
        // (see issue simdjson/simdjson#345), hence capacity + 3.
        if (len + 3 < len) {
            return ErrorCode.CAPACITY; // overflow, only on legacy 32-bit systems
        }
        long tapeCapacity = roundUpToMultipleOf64(len + 3);
        // A document with only zero-length strings could have capacity/3 strings and needs
        // capacity/3 * 5 bytes on the string buffer.
        if (5 * (len / 3) + SimdjsonConstants.SIMDJSON_PADDING < SimdjsonConstants.SIMDJSON_PADDING) {
            return ErrorCode.CAPACITY; // overflow
        }
        long stringCapacity = roundUpToMultipleOf64(5 * (len / 3) + SimdjsonConstants.SIMDJSON_PADDING);
        try {
            Arena current = ensureArena();
            this.tape = current.allocate(tapeCapacity * 8);
            this.stringBuf = current.allocate(stringCapacity);
        } catch (OutOfMemoryError e) {
            allocatedCapacity = 0;
            releaseArena();
            return ErrorCode.MEMALLOC;
        }
        // Technically the allocated capacity might be larger than len.
        this.allocatedCapacity = len;
        return ErrorCode.SUCCESS;
    }

    /**
     * Capacity in bytes, in terms of how many bytes of input JSON we can support.
     *
     * @return the allocated capacity in bytes
     */
    public long capacity() {
        return allocatedCapacity;
    }

    /**
     * The structural tape: a segment of {@code uint64_t} entries.
     *
     * @return the tape segment, or {@code null} if not allocated
     */
    public MemorySegment tape() {
        return tape;
    }

    /**
     * The string buffer: a segment of {@code uint8_t}.
     *
     * @return the string buffer segment, or {@code null} if not allocated
     */
    public MemorySegment stringBuf() {
        return stringBuf;
    }

    /** Round a byte count up to a multiple of 64 ({@code SIMDJSON_ROUNDUP_N}). */
    private static long roundUpToMultipleOf64(long value) {
        long mask = 63L;
        return (value + mask) & ~mask;
    }

    private Arena ensureArena() {
        if (arena == null) {
            arena = Arena.ofConfined();
        }
        return arena;
    }

    private void releaseArena() {
        if (arena != null) {
            arena.close();
            arena = null;
        }
        tape = null;
        stringBuf = null;
    }

    @Override
    public void close() {
        releaseArena();
    }
}