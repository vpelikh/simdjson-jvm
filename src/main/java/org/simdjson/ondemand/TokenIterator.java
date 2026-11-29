package org.simdjson.ondemand;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Iterates through the JSON tokens ({@code { } [ ] , : "&lt;string&gt;" 123 true false null})
 * detected by stage 1.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::token_iterator}
 * ({@code generic/ondemand/token_iterator.h}, {@code token_iterator-inl.h}). It walks the
 * structural-index array produced by stage 1. In C++ a {@code token_position} is a pointer
 * into that array; here it is an {@code int} index, which the iterator resolves against the
 * {@code uint32_t} structural-index {@link MemorySegment}.
 *
 * <p><b>Internal:</b> this is not intended for external use.
 */
final class TokenIterator {

    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;

    /** The JSON buffer. */
    private final MemorySegment buf;

    /** Current position in the structural-index array (index, not byte offset). */
    private int position;

    /** The structural-index array (a segment of {@code uint32_t}). */
    private final MemorySegment structuralIndexes;

    TokenIterator(MemorySegment buf, MemorySegment structuralIndexes, int position) {
        this.buf = buf;
        this.structuralIndexes = structuralIndexes;
        this.position = position;
    }

    /** Copy constructor. */
    TokenIterator(TokenIterator other) {
        this(other.buf, other.structuralIndexes, other.position);
    }

    /** The JSON buffer. */
    MemorySegment buf() {
        return buf;
    }

    /** Current position (index into the structural-index array). */
    int position() {
        return position;
    }

    /** Set the current position. */
    void setPosition(int targetPosition) {
        this.position = targetPosition;
    }

    /** The structural index at the given position. */
    int peekIndex(int pos) {
        return structuralIndexes.get(INT, pos * 4L);
    }

    /** The byte offset in the JSON of the structural index at the given position. */
    long peekOffset(int pos) {
        return peekIndex(pos) & 0xFFFFFFFFL;
    }

    /**
     * Advance to the next token, returning the byte offset in the JSON of the current one.
     * {@code return_current_and_advance}.
     */
    public long returnCurrentAndAdvance() {
        return peekOffset(position++);
    }

    /**
     * The byte offset of the token at a position relative to the current one.
     *
     * @param delta the relative position (e.g. {@code 0} = current, {@code 1} = next,
     *        {@code -1} = previous)
     * @return the JSON byte offset
     */
    public long peek(int delta) {
        return peekOffset(position + delta);
    }

    /** The byte offset of the token at an absolute position. */
    long peekAt(int pos) {
        return peekOffset(pos);
    }

    /**
     * The maximum length of the JSON text of the given token (index into the structural-array).
     *
     * @param pos the absolute position
     * @return the length, including any trailing whitespace
     */
    long peekLength(int pos) {
        // In the last batch of a document_stream, the index past the end of the structural
        // indexes holds the start of the truncated bytes (see truncatedBytes()), which can come
        // before the end of the input: a token at the end is then empty, and its length must
        // not wrap around to a huge unsigned value.
        long v0 = peekIndex(pos) & 0xFFFFFFFFL;
        long v1 = peekIndex(pos + 1) & 0xFFFFFFFFL;
        return v1 > v0 ? v1 - v0 : 0;
    }

    /**
     * The maximum length of the root token at {@code position} ({@code peek_root_length}):
     * the minimum of the distance to {@code position+1} and {@code position+2}.
     *
     * <p>Ports the C++ {@code uint32_t} return faithfully: the C++ code computes both 32-bit
     * differences and selects the smaller, but a negative difference wraps to a huge unsigned
     * value and is therefore never selected. This matters at the last document of a
     * comma/json_sequence batch, where {@code position+2} may point at a stale (earlier) index.
     */
    long peekRootLength(int pos) {
        long v0 = peekIndex(pos) & 0xFFFFFFFFL;
        long v1 = peekIndex(pos + 1) & 0xFFFFFFFFL;
        long v2 = peekIndex(pos + 2) & 0xFFFFFFFFL;
        long d1 = v1 - v0;
        long d2 = v2 - v0;
        // C++ uint32 wrap: a negative d2 becomes huge, so d1 wins; otherwise pick the smaller.
        return (d2 < 0 || d2 >= d1) ? d1 : d2;
    }
}