package org.simdjson.internal;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * An open container on the tape: where, on the tape, the scope ({@code &#91;} or
 * {@code &#123;}) begins, and how many elements are in the scope.
 *
 * <p>1:1 port of the C++ {@code open_container} struct defined in
 * {@code generic/dom_parser_implementation.h}:
 * <blockquote><pre>
 * // expectation: sizeof(open_container) = 64/8.
 * struct open_container {
 *   uint32_t tape_index; // where, on the tape, does the scope ([,{) begins
 *   uint32_t count;      // how many elements in the scope
 * };
 * </pre></blockquote>
 *
 * <p>In C++ an {@code open_container} is a plain 8-byte value read directly out of
 * the contiguous {@code open_container[]} array owned by the parser, accessed with
 * array indexing: {@code open_containers[depth].tape_index} and
 * {@code open_containers[depth].count}. This port mirrors that exactly: instead of
 * materializing a container object (which would allocate per access), it is a static
 * utility whose methods read and write fields directly at the byte offset
 * {@code depth * BYTE_SIZE} within the backing segment. No object is ever allocated.
 */
public final class OpenContainer {

    /** {@code sizeof(open_container)}: two {@code uint32_t} fields, 8 bytes. */
    public static final long BYTE_SIZE = 8;

    /** Byte offset of {@code tape_index} within an open container. */
    private static final long TAPE_INDEX_OFFSET = 0;
    /** Byte offset of {@code count} within an open container. */
    private static final long COUNT_OFFSET = 4;

    private OpenContainer() {
        // static utility
    }

    /**
     * The byte offset of a container at the given depth within its backing segment.
     *
     * @param depth the depth (element index) of the container
     * @return the byte offset, {@code depth * BYTE_SIZE}
     */
    public static long offsetOf(long depth) {
        return depth * BYTE_SIZE;
    }

    /**
     * Where, on the tape, the scope ({@code &#91;} or {@code &#123;}) at the given depth begins.
     *
     * <p>This is the translation of {@code open_containers[depth].tape_index}.
     *
     * @param openContainers the parser's {@code open_container[]} backing segment
     * @param depth the depth (element index)
     */
    public static int tapeIndex(MemorySegment openContainers, long depth) {
        return openContainers.get(ValueLayout.JAVA_INT, offsetOf(depth) + TAPE_INDEX_OFFSET);
    }

    /**
     * Set where, on the tape, the scope at the given depth begins.
     *
     * <p>This is the translation of {@code open_containers[depth].tape_index = value}.
     *
     * @param openContainers the parser's {@code open_container[]} backing segment
     * @param depth the depth (element index)
     * @param tapeIndex the new tape index
     */
    public static void tapeIndex(MemorySegment openContainers, long depth, int tapeIndex) {
        openContainers.set(ValueLayout.JAVA_INT, offsetOf(depth) + TAPE_INDEX_OFFSET, tapeIndex);
    }

    /**
     * How many elements are in the scope at the given depth.
     *
     * <p>This is the translation of {@code open_containers[depth].count}.
     *
     * @param openContainers the parser's {@code open_container[]} backing segment
     * @param depth the depth (element index)
     */
    public static int count(MemorySegment openContainers, long depth) {
        return openContainers.get(ValueLayout.JAVA_INT, offsetOf(depth) + COUNT_OFFSET);
    }

    /**
     * Set how many elements are in the scope at the given depth.
     *
     * <p>This is the translation of {@code open_containers[depth].count = value}.
     *
     * @param openContainers the parser's {@code open_container[]} backing segment
     * @param depth the depth (element index)
     * @param count the new element count
     */
    public static void count(MemorySegment openContainers, long depth, int count) {
        openContainers.set(ValueLayout.JAVA_INT, offsetOf(depth) + COUNT_OFFSET, count);
    }

    /**
     * Where, on the tape, the scope at the given depth begins, as an unsigned
     * {@code uint32_t}.
     *
     * @param openContainers the parser's {@code open_container[]} backing segment
     * @param depth the depth (element index)
     */
    public static long unsignedTapeIndex(MemorySegment openContainers, long depth) {
        return tapeIndex(openContainers, depth) & 0xFFFFFFFFL;
    }

    /**
     * The element count at the given depth, as an unsigned {@code uint32_t}.
     *
     * @param openContainers the parser's {@code open_container[]} backing segment
     * @param depth the depth (element index)
     */
    public static long unsignedCount(MemorySegment openContainers, long depth) {
        return count(openContainers, depth) & 0xFFFFFFFFL;
    }
}