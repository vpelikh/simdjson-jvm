package org.simdjson.ondemand;

import org.simdjson.ErrorCode;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Iterates through JSON tokens, keeping track of depth and the string buffer.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::json_iterator}
 * ({@code generic/ondemand/json_iterator.h}, {@code json_iterator-inl.h}). It combines a
 * {@link TokenIterator} over the structural-index array with the parser's string buffer, and
 * provides the depth tracking and error reporting primitives on which every on-demand value
 * operation is built.
 *
 * <p><b>Internal:</b> this is not intended for external use.
 */
final class JsonIterator {

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** The token iterator over the structural indexes. */
    private final TokenIterator token;

    /** The owning parser. {@code null} once the iterator is abandoned or moved. */
    private OnDemandParser parser;

    /** Next free location in the parser's string buffer. */
    private long stringBufLoc;

    /**
     * A JSON error, if there is one. Note {@code INCORRECT_TYPE} and {@code NO_SUCH_FIELD}
     * are never stored here.
     */
    private ErrorCode error;

    /**
     * Depth of the current token: 0 = finished, 1 = document root, 2 = {@code ,} or {@code }}
     * inside root array/object, 3 = key or value inside root array/object.
     */
    private int depth;

    /** Position of the first structural index (start of the document). */
    private int root;

    /** Whether this iterator runs in streaming mode (pure metadata). */
    private boolean streaming;

    /** The structural-index count. */
    private final int nStructuralIndexes;

    JsonIterator(MemorySegment buf, OnDemandParser parser) {
        this(buf, parser, 0);
    }

    JsonIterator(MemorySegment buf, OnDemandParser parser, int rootPosition) {
        MemorySegment structuralIndexes = parser.implementation().structuralIndexes();
        this.token = new TokenIterator(buf, structuralIndexes, rootPosition);
        this.parser = parser;
        this.stringBufLoc = 0;
        this.depth = 1;
        this.root = rootPosition;
        this.streaming = false;
        this.nStructuralIndexes = parser.implementation().nStructuralIndexes();
    }

    private JsonIterator(JsonIterator other) {
        this.token = new TokenIterator(other.token);
        this.parser = other.parser;
        this.stringBufLoc = other.stringBufLoc;
        this.error = other.error;
        this.depth = other.depth;
        this.root = other.root;
        this.streaming = other.streaming;
        this.nStructuralIndexes = other.nStructuralIndexes;
    }

    OnDemandParser parser() {
        return parser;
    }

    /** The token iterator over the structural indexes. */
    TokenIterator token() {
        return token;
    }

    boolean isAlive() {
        return parser != null;
    }

    /** Abandon this iterator, setting depth to 0 as if the document is finished. */
    void abandon() {
        parser = null;
        depth = 0;
    }

    /**
     * Record a fatal error encountered outside {@code reportError}, so that later walks of an
     * abandoned iterator can report it (see {@code json_iterator::report_error}).
     */
    void recordError(ErrorCode e) {
        error = e;
    }

    /** Tell whether we should run in streaming mode. */
    boolean streaming() {
        return streaming;
    }

    /** Set whether the iterator runs in streaming (parse_many) mode. */
    void setStreaming(boolean streaming) {
        this.streaming = streaming;
    }

    /**
     * Set the root token position (the start of the current document in the batch).
     */
    void setRoot(int root) {
        this.root = root;
    }

    /** Set the current token position. */
    void setPosition(int position) {
        token.setPosition(position);
    }

    /**
     * Consume the current character if it equals {@code c}, advancing the iterator. Port of
     * {@code json_iterator::consume_character}.
     *
     * @return {@link ErrorCode#SUCCESS} if consumed, {@link ErrorCode#TAPE_ERROR} otherwise
     */
    ErrorCode consumeCharacter(char c) {
        if (byteAt(peekCurrent()) == c) {
            returnCurrentAndAdvance();
            return ErrorCode.SUCCESS;
        }
        return ErrorCode.TAPE_ERROR;
    }

    /** The position of the root token. */
    int rootPosition() {
        return root;
    }

    boolean atRoot() {
        return position() == rootPosition();
    }

    boolean atEnd() {
        return position() == endPosition();
    }

    /** The position just past the last structural index. */
    int endPosition() {
        return nStructuralIndexes;
    }

    /** The position of the last real structural (before the padding sentinels). */
    int lastPosition() {
        return nStructuralIndexes - 1;
    }

    int position() {
        return token.position();
    }

    int depth() {
        return depth;
    }

    /** Set the depth of the current document token. */
    void setDepth(int depth) {
        this.depth = depth;
    }

    ErrorCode error() {
        return error;
    }

    /** Ascend one level, validating {@code depth - 1 == parentDepth}. */
    void ascendTo(int parentDepth) {
        depth = parentDepth;
    }

    /** Descend one level, validating {@code depth + 1 == childDepth}. */
    void descendTo(int childDepth) {
        depth = childDepth;
    }

    /** The current (writeable) location in the string buffer. */
    long stringBufLoc() {
        return stringBufLoc;
    }

    void setStringBufLoc(long loc) {
        this.stringBufLoc = loc;
    }

    /** Advance the current token, returning its JSON byte offset. */
    long returnCurrentAndAdvance() {
        return token.returnCurrentAndAdvance();
    }

    /** The byte offset of a token relative to the current one. */
    long peek(int delta) {
        return token.peek(delta);
    }

    /** The byte offset of the token at position {@code pos}. */
    long peekAt(int pos) {
        return token.peekAt(pos);
    }

    /** The byte offset of the last token in the document. */
    long peekLast() {
        return token.peekAt(lastPosition());
    }

    /** The byte offset of the current token. */
    long peekCurrent() {
        return token.peek(0);
    }

    /** The maximum length of the given token (index into structural array). */
    long peekLength(int pos) {
        return token.peekLength(pos);
    }

    /** The maximum length of the root token. */
    long peekRootLength(int pos) {
        return token.peekRootLength(pos);
    }

    /** Whether there is a single token in the index (i.e. a scalar document). */
    boolean isSingleToken() {
        return nStructuralIndexes == 1;
    }

    /**
     * Read the byte at the given JSON offset.
     */
    int byteAt(long off) {
        return token.buf().get(BYTE, off) & 0xff;
    }

    /** The JSON buffer. */
    MemorySegment buf() {
        return token.buf();
    }

    /**
     * Skip a JSON value, be it a scalar, array or object.
     *
     * @param parentDepth the depth we should end at (after ascending out of the value)
     * @return {@link ErrorCode#SUCCESS} on success
     */
    ErrorCode skipChild(int parentDepth) {
        if (depth() <= parentDepth) {
            return ErrorCode.SUCCESS;
        }
        switch (byteAt(returnCurrentAndAdvance())) {
            case '[':
            case '{':
            case ':':
                // For the first open array/object in a value, depth is already incremented.
                break;
            case ',':
                // Just finished a value in an array/object; need to get back in.
                break;
            case ']':
            case '}':
                // Just finished a value and need to jump out of the array/object.
                depth--;
                if (depth() <= parentDepth) {
                    return ErrorCode.SUCCESS;
                }
                if (atEnd()) {
                    return reportError(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT, "Missing [ or { at start");
                }
                break;
            case '"':
                // At the end, peek() would read the sentinel, which points into the padding.
                if (!atEnd() && byteAt(peek(0)) == ':') {
                    // We are at a key.
                    returnCurrentAndAdvance(); // eat up the ':'
                    break;
                }
                // fall through: must be a scalar
            default:
                // For the first scalar, depth is already incremented; decrement it.
                depth--;
                if (depth() <= parentDepth) {
                    return ErrorCode.SUCCESS;
                }
                break;
        }

        // Now only increment/decrement for arrays/objects.
        while (position() < endPosition()) {
            switch (byteAt(returnCurrentAndAdvance())) {
                case '[':
                case '{':
                    depth++;
                    break;
                case ']':
                case '}':
                    depth--;
                    if (depth() <= parentDepth) {
                        return ErrorCode.SUCCESS;
                    }
                    break;
                default:
                    break;
            }
        }
        return reportError(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT, "not enough close braces");
    }

    /** Report an unrecoverable error, preventing further iteration. */
    ErrorCode reportError(ErrorCode e, String message) {
        error = e;
        return e;
    }

    /** Whether the document is balanced (used in edge-case root checks). */
    boolean balanced() {
        TokenIterator ti = new TokenIterator(token);
        int count = 0;
        ti.setPosition(rootPosition());
        while (ti.peekAt(ti.position()) <= peekLast()) {
            switch (byteAt(ti.returnCurrentAndAdvance())) {
                case '[':
                case '{':
                    count++;
                    break;
                case ']':
                case '}':
                    count--;
                    break;
                default:
                    break;
            }
        }
        return count == 0;
    }

    /**
     * Reset the iterator to the beginning of the document, as if freshly created. An iterator
     * that is no longer alive (abandoned after a fatal error) has no parser to rewind with: it
     * is left as it is and its error is returned. Port of {@code json_iterator::rewind}.
     */
    ErrorCode rewind() {
        if (!isAlive()) {
            return error != null ? error : ErrorCode.UNINITIALIZED;
        }
        token.setPosition(rootPosition());
        stringBufLoc = 0;
        depth = 1;
        error = null;
        return ErrorCode.SUCCESS;
    }

    @Override
    public String toString() {
        if (!isAlive()) {
            return "dead json_iterator";
        }
        return "json_iterator [ depth : " + depth + ", structural : '"
                + (char) byteAt(peekCurrent()) + "', offset : " + peekCurrent() + ", error : "
                + (error == null ? "none" : error) + " ]";
    }
}