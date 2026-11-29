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

    /** The parser being driven (its buf/len/openContainers/maxDepth). */
    private final DomParserImpl domParser;

    /** Current nesting depth. */
    private int depth;

    /** Whether parsing an unpadded buffer. */
    private final boolean unpadded;

    /**
     * Offset returned instead of a structural index past the end of a bounded batch. Reading its
     * byte yields 0 — no delimiter, no closer, no quote — so the walk fails closed with a
     * TAPE_ERROR. Mirrors the C++ {@code streaming_eof_sentinel} used by the bounded
     * {@code json_iterator::peek}/{@code advance} templates.
     */
    private static final long BATCH_END_OFFSET = -1L;

    /**
     * Whether this walk must stop consuming structural indexes at the end of the batch (set once
     * per walk in {@link #beginWalk}, mirroring {@code dom_parser_implementation::_bounded_batch}
     * and the {@code stage2_next_function} selection of {@code document_stream::load_stage2}).
     */
    private boolean boundedBatch;

    /**
     * The structural-indexes segment, cached from {@code domParser.structuralIndexes()}. It is read
     * on every {@link #advance()}/{@link #peek()} (i.e. per token), so caching the reference avoids
     * walking the {@code domParser} field chain each time.
     */
    private final MemorySegment structuralIndexes;

    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;

    /**
     * Selects the stage-2 walk implementation. {@code recursive} (default) is the port shape used
     * everywhere; {@code flat} is the C++ {@code is_array}-driven state machine, kept so the two can
     * be A/B-compared on a wide (AVX2/AVX-512) host where the recursion's relative cost differs.
     * Set via {@code -Dsimdjson.stage2.walk=flat}.
     */
    private static final boolean FLAT_WALK =
            "flat".equalsIgnoreCase(System.getProperty("simdjson.stage2.walk", "recursive"));

    /**
     * Container-type stack for the flat walk ({@code dom_parser.is_array[depth]} in C++). Entry
     * {@code d} is true when the container opened at that depth is an array. Unused on the
     * recursive path.
     */
    private boolean[] isArray;

    // Flat-walk state labels (see walkDocumentFlat).
    private static final int S_OBJECT_BEGIN = 1;
    private static final int S_OBJECT_FIELD = 2;
    private static final int S_OBJECT_CONTINUE = 3;
    private static final int S_ARRAY_BEGIN = 4;
    private static final int S_ARRAY_VALUE = 5;
    private static final int S_ARRAY_CONTINUE = 6;
    private static final int S_SCOPE_END = 7;
    private static final int S_DOCUMENT_END = 8;

    /**
     * Create an iterator capable of walking a JSON document that has passed through stage 1.
     *
     * @param domParser               the parser whose buffers are used
     * @param startStructuralIndex    the structural index to begin at (0 for a fresh document)
     */
    public JsonIterator(DomParserImpl domParser, long startStructuralIndex) {
        this.domParser = domParser;
        this.buf = domParser.buf();
        this.structuralIndexes = domParser.structuralIndexes();
        this.nextStructuralByteOffset = startStructuralIndex * 4L;
        this.unpadded = domParser.unpadded();
        this.isArray = FLAT_WALK ? new boolean[(int) domParser.maxDepth() + 2] : null;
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
        return structuralIndexes;
    }

    private int currentStructuralIndex() {
        return structuralIndexes().get(INT, nextStructuralByteOffset);
    }

    /** The byte offset of the current token (peek the next token without advancing). */
    public long peek() {
        if (boundedBatch && nextStructuralByteOffset / 4 >= domParser.nStructuralIndexes()) {
            return BATCH_END_OFFSET; // bounded batch: the sentinel and stale slots are off-limits
        }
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
        if (boundedBatch && nextStructuralByteOffset / 4 >= domParser.nStructuralIndexes()) {
            return BATCH_END_OFFSET; // bounded batch: do not consume or dereference past it
        }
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
        beginWalk(streaming);
        if (FLAT_WALK) {
            return walkDocumentFlat(builder, streaming);
        }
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

    /**
     * The C++ {@code walk_document} flat state machine ({@code goto}-driven in C++), selected by
     * {@code -Dsimdjson.stage2.walk=flat}. It reads {@code isArray[depth]} at {@code scope_end} to
     * decide whether to resume the enclosing object or array continuation, exactly as upstream.
     * Kept alongside the recursive walk (the default) for wide-host A/B comparison; correctness is
     * covered by the same suite.
     */
    private ErrorCode walkDocumentFlat(TapeBuilder builder, boolean streaming) {
        if (atEof()) {
            return ErrorCode.EMPTY;
        }
        ErrorCode ec;
        ec = builder.visitDocumentStart(this);
        if (ec != ErrorCode.SUCCESS) {
            return ec;
        }

        int state;

        // Read first value (the C++ `{ ... }` block before `goto document_end`).
        {
            long value = advance();
            int c = byteAt(value);
            if (!streaming) {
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
                        state = S_DOCUMENT_END;
                        break;
                    }
                    state = S_OBJECT_BEGIN;
                    break;
                case '[':
                    if (byteAt(peek()) == ']') {
                        advance();
                        ec = builder.visitEmptyArray(this);
                        if (ec != ErrorCode.SUCCESS) {
                            return ec;
                        }
                        state = S_DOCUMENT_END;
                        break;
                    }
                    state = S_ARRAY_BEGIN;
                    break;
                default:
                    ec = builder.visitRootPrimitive(this, value);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    state = S_DOCUMENT_END;
                    break;
            }
        }

        while (true) {
            switch (state) {
                case S_OBJECT_BEGIN: {
                    depth++;
                    if (depth >= domParser.maxDepth()) {
                        return ErrorCode.DEPTH_ERROR;
                    }
                    isArray[depth] = false;
                    ec = builder.visitObjectStart(this);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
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
                    state = S_OBJECT_FIELD;
                    break;
                }
                case S_OBJECT_FIELD: {
                    if (byteAt(advance()) != ':') {
                        return ErrorCode.TAPE_ERROR;
                    }
                    long value = advance();
                    int cv = byteAt(value);
                    if (value == BATCH_END_OFFSET) {
                        return ErrorCode.TAPE_ERROR; // bounded batch exhausted mid-value
                    }
                    switch (cv) {
                        case '{':
                            if (byteAt(peek()) == '}') {
                                advance();
                                ec = builder.visitEmptyObject(this);
                                if (ec != ErrorCode.SUCCESS) {
                                    return ec;
                                }
                                state = S_OBJECT_CONTINUE;
                            } else {
                                state = S_OBJECT_BEGIN;
                            }
                            break;
                        case '[':
                            if (byteAt(peek()) == ']') {
                                advance();
                                ec = builder.visitEmptyArray(this);
                                if (ec != ErrorCode.SUCCESS) {
                                    return ec;
                                }
                                state = S_OBJECT_CONTINUE;
                            } else {
                                state = S_ARRAY_BEGIN;
                            }
                            break;
                        default:
                            ec = builder.visitPrimitive(this, value, cv);
                            if (ec != ErrorCode.SUCCESS) {
                                return ec;
                            }
                            state = S_OBJECT_CONTINUE;
                            break;
                    }
                    break;
                }
                case S_OBJECT_CONTINUE: {
                    switch (byteAt(advance())) {
                        case ',':
                            ec = builder.incrementCount(this);
                            if (ec != ErrorCode.SUCCESS) {
                                return ec;
                            }
                            long key = advance();
                            if (byteAt(key) != '"') {
                                return ErrorCode.TAPE_ERROR;
                            }
                            ec = builder.visitKey(this, key);
                            if (ec != ErrorCode.SUCCESS) {
                                return ec;
                            }
                            state = S_OBJECT_FIELD;
                            break;
                        case '}':
                            ec = builder.visitObjectEnd(this);
                            if (ec != ErrorCode.SUCCESS) {
                                return ec;
                            }
                            state = S_SCOPE_END;
                            break;
                        default:
                            return ErrorCode.TAPE_ERROR;
                    }
                    break;
                }
                case S_SCOPE_END: {
                    depth--;
                    if (depth == 0) {
                        state = S_DOCUMENT_END;
                    } else if (isArray[depth]) {
                        state = S_ARRAY_CONTINUE;
                    } else {
                        state = S_OBJECT_CONTINUE;
                    }
                    break;
                }
                case S_ARRAY_BEGIN: {
                    depth++;
                    if (depth >= domParser.maxDepth()) {
                        return ErrorCode.DEPTH_ERROR;
                    }
                    isArray[depth] = true;
                    ec = builder.visitArrayStart(this);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    ec = builder.incrementCount(this);
                    if (ec != ErrorCode.SUCCESS) {
                        return ec;
                    }
                    state = S_ARRAY_VALUE;
                    break;
                }
                case S_ARRAY_VALUE: {
                    long value = advance();
                    int cv = byteAt(value);
                    if (value == BATCH_END_OFFSET) {
                        return ErrorCode.TAPE_ERROR; // bounded batch exhausted mid-value
                    }
                    switch (cv) {
                        case '{':
                            if (byteAt(peek()) == '}') {
                                advance();
                                ec = builder.visitEmptyObject(this);
                                if (ec != ErrorCode.SUCCESS) {
                                    return ec;
                                }
                                state = S_ARRAY_CONTINUE;
                            } else {
                                state = S_OBJECT_BEGIN;
                            }
                            break;
                        case '[':
                            if (byteAt(peek()) == ']') {
                                advance();
                                ec = builder.visitEmptyArray(this);
                                if (ec != ErrorCode.SUCCESS) {
                                    return ec;
                                }
                                state = S_ARRAY_CONTINUE;
                            } else {
                                state = S_ARRAY_BEGIN;
                            }
                            break;
                        default:
                            ec = builder.visitPrimitive(this, value, cv);
                            if (ec != ErrorCode.SUCCESS) {
                                return ec;
                            }
                            state = S_ARRAY_CONTINUE;
                            break;
                    }
                    break;
                }
                case S_ARRAY_CONTINUE: {
                    switch (byteAt(advance())) {
                        case ',':
                            ec = builder.incrementCount(this);
                            if (ec != ErrorCode.SUCCESS) {
                                return ec;
                            }
                            state = S_ARRAY_VALUE;
                            break;
                        case ']':
                            ec = builder.visitArrayEnd(this);
                            if (ec != ErrorCode.SUCCESS) {
                                return ec;
                            }
                            state = S_SCOPE_END;
                            break;
                        default:
                            return ErrorCode.TAPE_ERROR;
                    }
                    break;
                }
                case S_DOCUMENT_END:
                    return documentEnd(builder, streaming);
                default:
                    return ErrorCode.TAPE_ERROR;
            }
        }
    }

    /** Object parser state: opening '{' (non-empty). Returns {@code SUCCESS} or an error. */
    private ErrorCode objectBegin(TapeBuilder builder) {
        depth++;
        if (depth >= domParser.maxDepth()) {
            return ErrorCode.DEPTH_ERROR;
        }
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
            if (value == BATCH_END_OFFSET) {
                // A bounded batch ran out of structures while the document still expects a
                // value: fail closed like the C++ bounded walk does on its eof sentinel.
                return ErrorCode.TAPE_ERROR;
            }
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
                    nested = builder.visitPrimitive(this, value, cv);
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
            if (value == BATCH_END_OFFSET) {
                // A bounded batch ran out of structures while the document still expects a
                // value: fail closed like the C++ bounded walk does on its eof sentinel.
                return ErrorCode.TAPE_ERROR;
            }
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
                    nested = builder.visitPrimitive(this, value, cv);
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
        if (off == BATCH_END_OFFSET) {
            // The bounded-batch sentinel: behave like the C++ static zero byte its peek() hands
            // out — it matches no delimiter, closer, quote or digit, so every comparison that
            // consumes it fails closed.
            return 0;
        }
        return buf.get(ValueLayout.JAVA_BYTE, off) & 0xff;
    }

    /**
     * Prepare per-walk state. {@code streaming} walks come from {@code parse_many} batches whose
     * structural-index array ends with a sentinel slot past the batch; when the byte that
     * sentinel points at could be mistaken for a document terminator ({@code ,}, {@code :},
     * {@code ]}, {@code }}) — or the last real structural sits where a value belongs
     * ({@code ,}, {@code :}, {@code [}, {@code &#123;}) — an invalid tail such as {@code [2}
     * before a cut {@code [[} would otherwise be accepted and the walk continue into stale
     * indexes. Mirror of the C++ {@code set_bounded_batch} + {@code stage2_next_function} pair;
     * instead of picking a second entry point once per batch we
     * re-derive the same decision per streaming walk, which is equivalent because stage 1 leaves
     * the batch's index bookkeeping untouched between documents.
     */
    private void beginWalk(boolean streaming) {
        boundedBatch = streaming && batchSentinelIsRisky();
    }

    /** Whether the current batch's sentinel or final structural sits on a risky byte. */
    private boolean batchSentinelIsRisky() {
        int n = domParser.nStructuralIndexes();
        if (n <= 0) {
            return false;
        }
        long endSlot = (long) n * 4;
        if (endSlot > structuralIndexes().byteSize()) {
            return false; // cannot read the sentinel: bound conservatively? keep unchecked
        }
        int sentinel = structuralIndexes().get(INT, endSlot);
        int last = structuralIndexes().get(INT, endSlot - 4);
        switch (buf.get(ValueLayout.JAVA_BYTE, (long) sentinel)) {
            case ',': case ':': case ']': case '}':
                return true;
            default:
                break;
        }
        switch (buf.get(ValueLayout.JAVA_BYTE, (long) last)) {
            case ',': case ':': case '[': case '{':
                return true;
            default:
                return false;
        }
    }
}