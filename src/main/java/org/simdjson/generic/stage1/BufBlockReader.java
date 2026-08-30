package org.simdjson.generic.stage1;

import java.lang.foreign.MemorySegment;

/**
 * Walks through a buffer in block-sized increments, loading the last part with spaces.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::buf_block_reader}
 * ({@code src/generic/stage1/buf_block_reader.h}). It drives the SIMD (Vector API)
 * stage-1 kernels, which process fixed-size blocks followed by a space-padded remainder.
 *
 * <p>It yields {@code stepSize}-byte {@link #fullBlock()} chunks followed by exactly one
 * {@link #getRemainder(MemorySegment)} block padded with spaces ({@code 0x20}). If the length is an
 * exact multiple of {@code stepSize}, there are zero full blocks and one remainder block of
 * exactly {@code stepSize} bytes with no padding. A zero-length input produces no effective
 * remainder bytes (returns 0).
 *
 * <p>In C++ {@code buf_block_reader} is a template parameterized on {@code STEP_SIZE}
 * (64/128/256); in Java the block size is a constructor argument.
 */
public final class BufBlockReader {

    /** The block size in bytes. */
    private final int stepSize;

    private final MemorySegment buf;
    private final long len;
    private final long lenMinusStep;
    private long idx;

    /**
     * Create a block reader over {@code buf} of length {@code len}.
     *
     * @param buf    the input buffer, readable for {@code len} bytes (plus padding)
     * @param len    the number of meaningful bytes
     * @param stepSize the block size (e.g. {@code 64} or {@code 128})
     */
    public BufBlockReader(MemorySegment buf, long len, int stepSize) {
        this.buf = buf;
        this.len = len;
        this.stepSize = stepSize;
        this.lenMinusStep = len < stepSize ? 0 : len - stepSize;
        this.idx = 0;
    }

    /** The current block index (byte offset into {@code buf}). */
    public long blockIndex() {
        return idx;
    }

    /** Whether there is another full block available. */
    public boolean hasFullBlock() {
        return idx < lenMinusStep;
    }

    /** The next full block, starting at {@link #blockIndex()}. */
    public MemorySegment fullBlock() {
        return buf.asSlice(idx, stepSize);
    }

    /**
     * The underlying buffer (not sliced). Together with {@link #blockOffset()} this lets the
     * hot path point a cost-free SIMD cursor at the current block instead of taking a per-block
     * {@link MemorySegment#asSlice(long, long)} (a slice allocates a view object).
     */
    public MemorySegment buf() {
        return buf;
    }

    /** The byte offset of the current block within {@link #buf()}. */
    public long blockOffset() {
        return idx;
    }

    /**
     * Get the last block, padded with spaces, into a {@link MemorySegment} that is exactly
     * {@code stepSize} bytes (the segment must have {@code stepSize} writable bytes).
     *
     * <p>There is always a last block with at least 1 byte, unless {@code len == 0}, in which
     * case the destination is filled with spaces and 0 is returned. In particular if
     * {@code len == stepSize} there are 0 full blocks and 1 remainder block of
     * {@code stepSize} bytes with no padding.
     *
     * @param dst the destination segment (of at least {@code stepSize} bytes) into which the
     *        remainder (and padding) is written
     * @return the number of effective characters in the last block
     */
    public long getRemainder(MemorySegment dst) {
        if (len == idx) { return 0; } // avoid copying with src==dst triggers sanitizer issues
        // pad the whole STEP_SIZE block with spaces (bulk fill)
        dst.fill((byte) 0x20);
        // copy the meaningful tail with a bulk memory copy (port of the C++ std::memcpy)
        long count = len - idx;
        dst.asSlice(0, count).copyFrom(buf.asSlice(idx, count));
        return count;
    }

    /**
     * Advance to the next block.
     */
    public void advance() {
        idx += stepSize;
    }
}