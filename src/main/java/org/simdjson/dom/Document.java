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

    /** Largest string buffer we will back with a {@code byte[]} (VMs cap arrays just below 2 GiB). */
    private static final long MAX_HEAP_ARRAY_BYTES = Integer.MAX_VALUE - 8L;

    /** Structural tape values (each {@code uint64_t}: 8-bit tag in the top byte, 56-bit payload). */
    private MemorySegment tape;

    /** String values: {@code [4-byte LE length][payload][null]} entries. */
    private MemorySegment stringBuf;

    /**
     * The primitive array backing {@link #stringBuf} when the buffer fits in a {@code byte[]}
     * (every document but the multi-gigabyte ones). Reading a string then needs one copy into the
     * {@code String}'s own array via {@code new String(byte[], int, int, UTF_8)}; through a native
     * segment it costs an extra intermediate {@code byte[]} plus a second copy; that staging buffer
     * was the dominant allocation of a string-reading traversal in {@code jmh -prof gc}. Always
     * {@code null} when {@code stringBuf} came from the arena instead.
     */
    private byte[] stringBufArray;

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
            if (stringCapacity <= MAX_HEAP_ARRAY_BYTES) {
                // Heap-backed so decoded strings can be built with a single copy; see stringBufArray.
                this.stringBufArray = new byte[(int) stringCapacity];
                this.stringBuf = MemorySegment.ofArray(stringBufArray);
            } else {
                // A >2 GiB string buffer cannot live in a Java array; keep the arena path and its
                // two-copy getString(). Unreachable for any document under ~1.2 GiB.
                this.stringBufArray = null;
                this.stringBuf = current.allocate(stringCapacity);
            }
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

    /**
     * The primitive array backing {@link #stringBuf()}, or {@code null} when the buffer was too
     * large to live in an array. Readers must fall back to copying through the segment when this is
     * {@code null}.
     *
     * @return the string-buffer backing array, or {@code null}
     */
    public byte[] stringBufArray() {
        return stringBufArray;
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
        stringBufArray = null;
    }

    @Override
    public void close() {
        releaseArena();
    }
}