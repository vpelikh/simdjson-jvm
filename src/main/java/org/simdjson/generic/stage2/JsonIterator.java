package org.simdjson.generic.stage2;

import org.simdjson.ErrorCode;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Walks the structural indexes of a JSON document, dispatching builder callbacks.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage2::json_iterator}
 * ({@code src/generic/stage2/json_iterator.h}). It is a hand-written state machine over the
 * structural-index array produced by stage 1, honoring the "walk" algorithm: it opens and
 * closes arrays and objects, validates colons and commas, and invokes a {@link TapeBuilder} for
 * each key, value (including empty containers) and scope boundary.
 *
 * <p>The only backend-specific behavior is that the string scanner passed to the builder is
 * selected by the {@code UNPADDED} flag (see {@link TapeBuilder}).
 */
public final class JsonIterator {

    /** The source JSON buffer. */
    private final MemorySegment buf;

    /** Cursor over the structural-index array (a {@code uint32_t} per index). */
    private long nextStructuralByteOffset;

    /** The parser being driven (its buf/len/isArray/openContainers/maxDepth). */
    private final DomParserImpl domParser;

    /** Current nesting depth. */
    private int depth;

    /** Whether parsing an unpadded buffer. */
    private final boolean unpadded;

    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;

    /**
     * Create an iterator capable of walking a JSON document that has passed through stage 1.
     *
     * @param domParser               the parser whose buffers are used
     * @param startStructuralIndex    the structural index to begin at (0 for a fresh document)
     */
    public JsonIterator(DomParserImpl domParser, long startStructuralIndex) {
        this.domParser = domParser;
        this.buf = domParser.buf();
        this.nextStructuralByteOffset = startStructuralIndex * 4L;
        this.unpadded = domParser.unpadded();
    }

    /** The source JSON buffer. */
    public MemorySegment buf() {
        return buf;
    }

    /** The parser being driven. */
    public DomParserImpl domParser() {
        return domParser;
    }

    /** The current nesting depth. */
    public int depth() {
        return depth;
    }

    private MemorySegment structuralIndexes() {
        return domParser.structuralIndexes();
    }

    private int currentStructuralIndex() {
        return structuralIndexes().get(INT, nextStructuralByteOffset);
    }

    /** The byte offset of the current token (peek the next token without advancing). */
    public long peek() {
        int idx = currentStructuralIndex();
        if (unpadded && idx >= domParser.len()) {
            return 0; // unpadded EOF sentinel
        }
        return idx;
    }

    /**
     * The byte offset of the structural token <em>following</em> the current one
     * ({@code *(iter.next_structural)} in C++). After {@link #advance()} this is the next
     * yet-unread structural index. Used by the builder to bound number-parsing reads.
     */
    public long nextStructuralOffset() {
        return structuralIndexes().get(INT, nextStructuralByteOffset);
    }

    /** The byte offset of the current token, advancing to the next. */
    public long advance() {
        int idx = currentStructuralIndex();
        nextStructuralByteOffset += 4;
        if (unpadded && idx >= domParser.len()) {
            return 0; // unpadded EOF sentinel
        }
        return idx;
    }

    /** The remaining length of the document from the start of the current token. */
    public long remainingLen() {
        return domParser.len() - (long) structuralIndexes().get(INT, nextStructuralByteOffset - 4);
    }

    /** Whether we are at the end of the document (no more tokens). */
    public boolean atEof() {
        return nextStructuralByteOffset / 4 >= domParser.nStructuralIndexes();
    }

    /** Whether we are at the beginning of the document. */
    public boolean atBeginning() {
        return nextStructuralByteOffset == 0;
    }

    /** The last structural byte in the document. */
    public byte lastStructural() {
        int lastIndex = structuralIndexes().get(INT, (long) (domParser.nStructuralIndexes() - 1) * 4);
        return buf.get(ValueLayout.JAVA_BYTE, lastIndex);
    }

    /**
     * Walk the document, invoking the {@link TapeBuilder} tape-building callbacks.
     *
     * @param builder   the tape-builder
     * @param streaming  whether this is a {@code parse_many} walk ({@code stage2Next})
     * @return the outcome
     */
    public ErrorCode walkDocument(TapeBuilder builder, boolean streaming) {
        //
        // Start the document.
        //
        if (atEof()) {
            return ErrorCode.EMPTY;
        }
        ErrorCode ec;
        ec = builder.visitDocumentStart(this);
        if (ec != ErrorCode.SUCCESS) {
            return ec;
        }

        // Read the first value.
        {
            long value = advance();
            int c = byteAt(value);

            if (!streaming) {
                // Make sure the outer object/array is closed before continuing.
                byte last = lastStructural();
                switch (c) {
                    case '{':
                        if (last != '}') {
                            return ErrorCode.TAPE_ERROR;
                        }
                        break;
                    case '[':
                        if (last != ']') {
                            return ErrorCode.TAPE_ERROR;
                        }
                        break;
                }
            }

            switch (c) {
                case '{':
                    if (byteAt(peek()) == '}') {
                        advance();
                        ec = builder.visitEmptyObject(this);
                        if (ec != ErrorCode.SUCCESS) {
                            return ec;
                        }
                        break;
                    }
                    ec = objectBegin(builder);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    break;
                case '[':
                    if (byteAt(peek()) == ']') {
                        advance();
                        ec = builder.visitEmptyArray(this);
                        if (ec != ErrorCode.SUCCESS) {
                            return ec;
                        }
                        break;
                    }
                    ec = arrayBegin(builder);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    break;
                default:
                    ec = builder.visitRootPrimitive(this, value);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    break;
            }
        }
        return documentEnd(builder, streaming);
    }

    /** Object parser state: opening '{' (non-empty). Returns {@code SUCCESS} or an error. */
    private ErrorCode objectBegin(TapeBuilder builder) {
        depth++;
        if (depth >= domParser.maxDepth()) {
            return ErrorCode.DEPTH_ERROR;
        }
        domParser.isArray().set(ValueLayout.JAVA_BOOLEAN, depth, false);
        ErrorCode ec = builder.visitObjectStart(this);
        if (ec != ErrorCode.SUCCESS) {
            return ec;
        }

        {
            long key = advance();
            if (byteAt(key) != '"') {
                return ErrorCode.TAPE_ERROR;
            }
            ec = builder.incrementCount(this);
            if (ec != ErrorCode.SUCCESS) {
                return ec;
            }
            ec = builder.visitKey(this, key);
            if (ec != ErrorCode.SUCCESS) {
                return ec;
            }
        }

        // object_field:
        while (true) {
            if (byteAt(advance()) != ':') {
                return ErrorCode.TAPE_ERROR;
            }
            long value = advance();
            int cv = byteAt(value);
            ErrorCode nested;
            switch (cv) {
                case '{':
                    if (byteAt(peek()) == '}') {
                        advance();
                        nested = builder.visitEmptyObject(this);
                    } else {
                        nested = objectBegin(builder);
                    }
                    break;
                case '[':
                    if (byteAt(peek()) == ']') {
                        advance();
                        nested = builder.visitEmptyArray(this);
                    } else {
                        nested = arrayBegin(builder);
                    }
                    break;
                default:
                    nested = builder.visitPrimitive(this, value);
                    break;
            }
            if (nested != ErrorCode.SUCCESS) {
                return nested;
            }

            // object_continue:
            switch (byteAt(advance())) {
                case ',':
                    ec = builder.incrementCount(this);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    {
                        long key = advance();
                        if (byteAt(key) != '"') {
                            return ErrorCode.TAPE_ERROR;
                        }
                        ec = builder.visitKey(this, key);
                        if (ec != ErrorCode.SUCCESS) {
                            return ec;
                        }
                    }
                    // loop back to object_field
                    break;
                case '}':
                    ec = builder.visitObjectEnd(this);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    return scopeEnd(builder);
                default:
                    return ErrorCode.TAPE_ERROR;
            }
        }
    }

    /** Array parser state: entry an '[' (or an element position). */
    private ErrorCode arrayBegin(TapeBuilder builder) {
        depth++;
        if (depth >= domParser.maxDepth()) {
            return ErrorCode.DEPTH_ERROR;
        }
        domParser.isArray().set(ValueLayout.JAVA_BOOLEAN, depth, true);
        ErrorCode ec = builder.visitArrayStart(this);
        if (ec != ErrorCode.SUCCESS) {
            return ec;
        }
        ec = builder.incrementCount(this);
        if (ec != ErrorCode.SUCCESS) {
            return ec;
        }

        // array_value:
        while (true) {
            long value = advance();
            int cv = byteAt(value);
            ErrorCode nested;
            switch (cv) {
                case '{':
                    if (byteAt(peek()) == '}') {
                        advance();
                        nested = builder.visitEmptyObject(this);
                    } else {
                        nested = objectBegin(builder);
                    }
                    break;
                case '[':
                    if (byteAt(peek()) == ']') {
                        advance();
                        nested = builder.visitEmptyArray(this);
                    } else {
                        nested = arrayBegin(builder);
                    }
                    break;
                default:
                    nested = builder.visitPrimitive(this, value);
                    break;
            }
            if (nested != ErrorCode.SUCCESS) {
                return nested;
            }

            // array_continue:
            switch (byteAt(advance())) {
                case ',':
                    ec = builder.incrementCount(this);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    // loop back to array_value
                    break;
                case ']':
                    ec = builder.visitArrayEnd(this);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    return scopeEnd(builder);
                default:
                    return ErrorCode.TAPE_ERROR;
            }
        }
    }

    /**
     * Shared scope-end logic (C++ {@code scope_end}): decrement depth and unwind. Returns
     * {@link ErrorCode#SUCCESS} so the enclosing {@link #walkDocument} (for the root
     * container) or the caller's loop (for a nested container) proceeds to its continue /
     * document-end handling.
     */
    private ErrorCode scopeEnd(TapeBuilder builder) {
        depth--;
        // When depth reaches 0 the enclosing walkDocument call performs documentEnd.
        return ErrorCode.SUCCESS;
    }

    private ErrorCode documentEnd(TapeBuilder builder, boolean streaming) {
        ErrorCode ec = builder.visitDocumentEnd(this);
        if (ec != ErrorCode.SUCCESS) {
            return ec;
        }

        domParser.setNextStructuralIndex((int) (nextStructuralByteOffset / 4));

        // If we didn't make it to the end, it's an error (non-streaming only).
        if (!streaming && domParser.nextStructuralIndex() != domParser.nStructuralIndexes()) {
            return ErrorCode.TAPE_ERROR;
        }
        return ErrorCode.SUCCESS;
    }

    private int byteAt(long off) {
        return buf.get(ValueLayout.JAVA_BYTE, off) & 0xff;
    }
}