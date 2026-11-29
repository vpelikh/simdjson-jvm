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

    // Depth change of each structural character when skipping: +1 for [ and {, -1 for ] and }.
    private static final int[] SKIP_DEPTH_DELTA = new int[256];

    // Class of the first token of a value: 0 for a scalar, 1 for an array or an object, 2 for a
    // token that cannot start a value: the C++ {@code value_start_class} table.
    private static final int[] VALUE_START_CLASS = new int[256];

    static {
        SKIP_DEPTH_DELTA['['] = 1;
        SKIP_DEPTH_DELTA['{'] = 1;
        SKIP_DEPTH_DELTA[']'] = -1;
        SKIP_DEPTH_DELTA['}'] = -1;
        VALUE_START_CLASS['['] = 1;
        VALUE_START_CLASS['{'] = 1;
        VALUE_START_CLASS[':'] = 2;
        VALUE_START_CLASS[','] = 2;
        VALUE_START_CLASS[']'] = 2;
        VALUE_START_CLASS['}'] = 2;
    }

    /**
     * Whether the structural character just consumed cannot follow the token before it: a value
     * or a key follows a colon, a comma or an opening bracket, and nothing else does. Port of
     * the C++ {@code json_iterator::out_of_place}; because every cursor here moves index by
     * index, the lookback reads the previous structural token rather than the raw preceding
     * byte, which makes it whitespace-tolerant by construction.
     */
    private boolean outOfPlace(int current) {
        if (depth <= 1 || position() < 2) {
            return false;
        }
        // A value or a key follows a colon, a comma or an opening bracket; nothing else does.
        int before = byteAt(peek(-2)) | 0x20;
        boolean afterStart = before == ':' || before == ',' || before == '{';
        int cur = current | 0x20;
        boolean ends = cur == ':' || cur == ',' || cur == '}';
        return afterStart == ends;
    }

    private ErrorCode outOfPlaceError() {
        return reportError(ErrorCode.TAPE_ERROR, "Missing comma, colon or value");
    }

    /**
     * Tells whether the string token whose close-brace we are looking at (followed by a colon) is
     * a key: after a colon or a bracket it is a value; after a comma it is a key only if its
     * container is an object. Port of the C++ {@code json_iterator::string_is_key}, including
     * its walk of the tokens after the colon: when that walk closes the enclosing container
     * with a brace, the string was a value inside an array, not a key.
     */
    private boolean stringIsKey() {
        // The caller consumed the string token, so the current slot is the colon that follows it.
        // Unlike C++ — whose skip machinery would eat these tokens next anyway — this probe must
        // not advance the cursor: when it says "value", the scalar fall-through re-reads tokens
        // from the colon onward through skipRest().
        int colonSlot = position();
        int before = colonSlot - 2 >= 0 ? byteAt(peekAt(colonSlot - 2)) : ':';
        if (before == '{') {
            return true;
        }
        if (before == ':' || before == '[') {
            return false;
        }
        int pos = colonSlot;
        int walkDepth = 0;
        while (pos < endPosition()) {
            walkDepth += SKIP_DEPTH_DELTA[byteAt(peekAt(pos++))];
            if (walkDepth < 0) {
                break;
            }
        }
        // Ran off the end: still inside an object, so a key. Otherwise the closer that dropped
        // the walk below zero decides: '}' means the colon really closed a key, ']' that the
        // string was an array value followed by a stray colon.
        return walkDepth >= 0 || byteAt(peekAt(pos - 1)) == '}';
    }

    /**
     * Skips the tokens of a container that was entered until the depth returns to
     * {@code parentDepth}. Port of the C++ {@code json_iterator::skip_rest}: with no logging
     * state to maintain, the table-driven loop is the only shape needed.
     */
    ErrorCode skipRest(int parentDepth) {
        while (position() < endPosition()) {
            depth += SKIP_DEPTH_DELTA[byteAt(returnCurrentAndAdvance())];
            if (depth <= parentDepth) {
                return ErrorCode.SUCCESS;
            }
        }
        return reportError(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT, "not enough close braces");
    }

    /**
     * Skips the value whose first token comes next, classifying only that token: a string and a
     * number take the same branch, a bracket enters the container-skip, and a colon, comma or
     * closing bracket where a value should start is out of place. Port of the C++
     * {@code json_iterator::skip_value}.
     */
    ErrorCode skipValue(int parentDepth) {
        int valueClass = VALUE_START_CLASS[byteAt(returnCurrentAndAdvance())];
        if (valueClass == 0) {
            depth--;
            return ErrorCode.SUCCESS;
        }
        if (valueClass == 2) {
            return outOfPlaceError();
        }
        return skipRest(parentDepth);
    }

    /**
     * Skips what is left of a child that was entered or read in part: at the first level of the
     * child we expect a key, a colon, a comma or the closing bracket; deeper, the general
     * {@link #skipChild} rules apply again. Port of the C++ {@code json_iterator::skip_partial}.
     */
    ErrorCode skipPartial(int parentDepth) {
        if (depth <= parentDepth) {
            return ErrorCode.SUCCESS;
        }
        if (depth != parentDepth + 1) {
            return skipChild(parentDepth);
        }
        // We are in the child container, past its start: at a key, a colon, a comma or the closing
        // bracket. Another value can only follow a missing comma.
        switch (byteAt(returnCurrentAndAdvance())) {
            case ',':
            case ':':
                return skipRest(parentDepth);
            case ']':
            case '}':
                depth--;
                return ErrorCode.SUCCESS;
            case '"':
                if (!atEnd() && byteAt(peek(0)) == ':') {
                    returnCurrentAndAdvance(); // eat up the ':'
                    return skipRest(parentDepth);
                }
                return outOfPlaceError();
            default:
                return outOfPlaceError();
        }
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
        int current = byteAt(returnCurrentAndAdvance());
        // Three ways a malformed value used to escape this skip: a string value followed by
        // a colon taken for a key, a colon, comma or closing bracket where a value should
        // start taken for the end of a value, and a value after a missing comma taken for
        // the unread child. Each shape is now rejected where it appears.
        if (outOfPlace(current)) {
            return outOfPlaceError();
        }
        switch (current) {
            case '[':
            case '{':
            case ':':
            case ',':
                // For the first open array/object in a value, depth is already incremented.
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
                // After a colon or a bracket, or when the walk out of the string lands outside an
                // object, the string is a value, not a key.
                if (!atEnd() && byteAt(peek(0)) == ':' && stringIsKey()) {
                    // We are at a key!!!
                    // This might happen if you just started an object and you skip it immediately.
                    returnCurrentAndAdvance(); // eat up the ':'
                    break; // important!!!
                }
                if (depth > 1 && position() >= 2 && byteAt(peek(-2)) == '{') {
                    return outOfPlaceError();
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

        return skipRest(parentDepth);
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