package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.generic.NumberParsing;
import org.simdjson.internal.JsonCharUtilsTables;
import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * A low-level value scanner.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::value_iterator}
 * ({@code generic/ondemand/value_iterator.h}, {@code value_iterator-inl.h}). It detects a
 * value's type, descends into or skips containers, and retrieves typed scalar values. This is
 * the workhorse behind {@link OnDemandValue}; it holds the {@link JsonIterator}, its own
 * depth, and the position where its value starts.
 *
 * <p><b>Internal:</b> this is not intended for external use.
 */
record ValueIterator(JsonIterator jsonIter, int depth, int startPosition) {

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** Little-endian {@code uint32} of {@code "true"}, matching AtomParsing. */
    private static final int ATOM_TRUE = 0x65757274;
    /** Little-endian {@code uint32} of {@code "fals"} (the head of "false"). */
    private static final int ATOM_FALS = 0x736c6166;
    /** Little-endian {@code uint32} of {@code "null"}. */
    private static final int ATOM_NULL = 0x6c6c756e;

    /**
     * Create a value iterator.
     *
     * @param jsonIter the underlying document iterator
     * @param depth the depth of this value
     * @param startPosition the position at which this value starts
     */
    public ValueIterator {
    }

    int position() {
        return jsonIter.position();
    }

    ErrorCode error() {
        return jsonIter.error();
    }

    // ------------------------------------------------------------------
    // Position / state helpers
    // ------------------------------------------------------------------

    boolean isAtStart() {
        return position() == startPosition();
    }

    boolean isAtContainerStart() {
        return position() == startPosition() + 1;
    }

    /** Whether the position is at the start (or one/two past it for an empty container). */
    boolean isAtIteratorStart() {
        int delta = position() - startPosition();
        return delta == 1 || delta == 2;
    }

    /** Whether the iterator is still open at or below this value's depth. */
    boolean isOpen() {
        return jsonIter.depth() >= depth();
    }

    boolean atStart() {
        return jsonIter.position() == startPosition();
    }

    boolean atEnd() {
        return jsonIter.atEnd();
    }

    boolean atFirstField() {
        return jsonIter.position() == startPosition() + 1;
    }

    /** Point the iterator back at this value's start. */
    void moveAtStart() {
        jsonIter.setDepth(depth);
        jsonIter.token().setPosition(startPosition);
    }

    /** Point the iterator just past this value's start (at the container start). */
    void moveAtContainerStart() {
        jsonIter.setDepth(depth);
        jsonIter.token().setPosition(startPosition + 1);
    }

    void abandon() {
        jsonIter.abandon();
    }

    /**
     * Record a fatal walk error on the shared iterator without abandoning it, mirroring the
     * C++ {@code json_iterator::report_error}. Recoverable codes (a bad type or a missing
     * field) must not end iteration, so they are ignored here. Once recorded, the lanes that
     * re-walk a document from its start report the stored error instead of parsing the broken
     * position again.
     */
    void recordWalkError(ErrorCode e) {
        if (e != null && e != ErrorCode.SUCCESS
                && e != ErrorCode.INCORRECT_TYPE && e != ErrorCode.NO_SUCH_FIELD) {
            jsonIter.recordError(e);
        }
    }

    /**
     * Record a fatal walk error and let go of the iterator, mirroring the C++
     * {@code json_iterator::report_error} + {@code abandon()} pairing. Recoverable codes leave
     * the iterator alone, exactly as in {@code recordWalkError}; unlike that helper, the walk
     * cannot be resumed afterwards, which is what stops a stream from serving the truncated
     * document it failed on.
     */
    void abandonFatal(ErrorCode e) {
        if (e != null && e != ErrorCode.SUCCESS
                && e != ErrorCode.INCORRECT_TYPE && e != ErrorCode.NO_SUCH_FIELD) {
            jsonIter.recordError(e);
            jsonIter.abandon();
        }
    }

    // ------------------------------------------------------------------
    // Scalar access
    // ------------------------------------------------------------------

    private byte byteAt(long off) {
        return jsonIter.buf().get(BYTE, off);
    }

    private int ubyte(long off) {
        return jsonIter.buf().get(BYTE, off) & 0xff;
    }

    /** The byte offset of the token at a position relative to this iterator. */
    long peekScalarBytes(String type, boolean atUnlessRoot) {
        if (!isAtStart()) {
            return jsonIter.peekAt(startPosition);
        }
        return jsonIter.peek(0);
    }

    /**
     * Whether this value is the document root (depth 1 at the root token). At the root, scalar
     * parsing must tolerate the buffer's zero padding after the content (the padded input is
     * zero-filled, not space-filled), so the scalar getters space-pad before parsing — matching
     * the root-aware accessors in {@code OnDemandDocument}.
     */
    private boolean isRootValue() {
        return depth() == 1 && startPosition() == jsonIter.rootPosition();
    }

    /**
     * Advance past a consumed scalar, ascending out of it.
     */
    void advanceScalar() {
        if (!isAtStart()) {
            return;
        }
        jsonIter.returnCurrentAndAdvance();
        jsonIter.ascendTo(depth - 1);
    }

    // ------------------------------------------------------------------
    // Number access (delegates to the shared numberparsing helpers)
    // ------------------------------------------------------------------

    long getUint64() {
        if (isRootValue()) {
            return getRootUint64(false);
        }
        long result = NumberParsing.parseUnsigned(jsonIter.buf(), peekScalarStart());
        advanceScalar();
        return result;
    }

    long getUint64InString() {
        if (isRootValue()) {
            return getRootUint64InString(false);
        }
        long result = NumberParsing.parseUnsignedInString(jsonIter.buf(), peekScalarStart());
        advanceScalar();
        return result;
    }

    long getInt64() {
        if (isRootValue()) {
            return getRootInt64(false);
        }
        long result = NumberParsing.parseInteger(jsonIter.buf(), peekScalarStart());
        advanceScalar();
        return result;
    }

    long getInt64InString() {
        if (isRootValue()) {
            return getRootInt64InString(false);
        }
        long result = NumberParsing.parseIntegerInString(jsonIter.buf(), peekScalarStart());
        advanceScalar();
        return result;
    }

    double getDouble() {
        if (isRootValue()) {
            return getRootDouble(false);
        }
        double result = NumberParsing.parseDouble(jsonIter.buf(), peekScalarStart());
        advanceScalar();
        return result;
    }

    double getDoubleInString() {
        if (isRootValue()) {
            return getRootDoubleInString(false);
        }
        double result = NumberParsing.parseDoubleInString(jsonIter.buf(), peekScalarStart());
        advanceScalar();
        return result;
    }

    boolean isNegative() {
        return NumberParsing.isNegative(jsonIter.buf(), peekScalarStart());
    }

    boolean isInteger() {
        return NumberParsing.isInteger(jsonIter.buf(), peekScalarStart());
    }

    NumberType getNumberType() {
        return NumberParsing.getNumberType(jsonIter.buf(), peekScalarStart());
    }

    OnDemandNumber getNumber() {
        // Single-pass port of C++ value_iterator::get_number(): numberparsing::parse_number
        // fills the number (determining type and value together). C++ does not advance the
        // scalar cursor here.
        OnDemandNumber num = new OnDemandNumber();
        ErrorCode error = NumberParsing.parseNumber(jsonIter.buf(), peekScalarStart(), num);
        if (error != ErrorCode.SUCCESS) {
            throw new SimdjsonError(error);
        }
        return num;
    }

    // ------------------------------------------------------------------
    // Boolean / null / string
    // ------------------------------------------------------------------

    private long peekScalarStart() {
        if (!isAtStart()) {
            return jsonIter.peekAt(startPosition);
        }
        return jsonIter.peek(0);
    }

    private boolean isStructuralOrWhitespace(long off) {
        return JsonCharUtilsTables.structural_or_whitespace[ubyte(off)];
    }

    boolean getBool() {
        if (isRootValue()) {
            return getRootBool(false);
        }
        long off = peekScalarStart();
        // Mirrors C++ value_iterator::parse_bool: not_false = str4ncmp(json, "fals") | (json[4] ^ 'e'),
        // so all five characters of "false" are validated.
        boolean notTrue = str4Ncmp(off, ATOM_TRUE) != 0;
        boolean notFalse = (str4Ncmp(off, ATOM_FALS) | (ubyte(off + 4) ^ 'e')) != 0;
        boolean error = (notTrue && notFalse) || !isStructuralOrWhitespace(off + (notTrue ? 5 : 4));
        if (error) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        advanceScalar();
        return !notTrue;
    }

    boolean isNull() {
        if (isRootValue()) {
            return isRootNull(false);
        }
        long off = peekScalarStart();
        boolean isNullString = str4Ncmp(off, ATOM_NULL) == 0 && isStructuralOrWhitespace(off + 4);
        if (!isNullString && ubyte(off) == 'n') {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        if (isNullString) {
            advanceScalar();
        }
        return isNullString;
    }

    RawJsonString getRawJsonString() {
        long json = peekScalarStart();
        if (ubyte(json) != '"') {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        advanceScalar();
        return new RawJsonString(jsonIter.buf(), json + 1);
    }

    String getString(boolean allowReplacement) {
        RawJsonString raw = getRawJsonString();
        return unescape(raw, allowReplacement);
    }

    String getWobblyString() {
        RawJsonString raw = getRawJsonString();
        // Wobbly unescape: reuse parseWobblyString through the parser.
        return unescapeWobbly(raw);
    }

    private String unescape(RawJsonString in, boolean allowReplacement) {
        // Once a fatal walk error has abandoned the iterator, replay its recorded code
        // instead of dereferencing the dropped parser.
        OnDemandParser alive = requireLiveParser();
        return alive.unescape(in, jsonIter, allowReplacement);
    }

    /** The owning parser while alive; otherwise the recorded fatal code (or out-of-order). */
    private OnDemandParser requireLiveParser() {
        OnDemandParser p = jsonIter.parser();
        if (p == null) {
            throw new SimdjsonError(jsonIter.error() != null
                    ? jsonIter.error() : ErrorCode.OUT_OF_ORDER_ITERATION);
        }
        return p;
    }

    private String unescapeWobbly(RawJsonString in) {
        // Use the same unescape with replacement; wobbly differs only in invalid-UTF-8
        // tolerance. DomParserImpl's parseWobblyString is exposed on the implementation.
        long dst = jsonIter.stringBufLoc();
        OnDemandParser p = requireLiveParser();
        int end = p.implementation().parseWobblyString(in.buf(), in.offset(), p.stringBuf(), dst);
        if (end < 0) {
            throw new SimdjsonError(ErrorCode.STRING_ERROR);
        }
        jsonIter.setStringBufLoc(end);
        byte[] bytes = new byte[end - (int) dst];
        MemorySegment.copy(jsonIter.parser().stringBuf(), ValueLayout.JAVA_BYTE, dst, bytes, 0, bytes.length);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // Containers
    // ------------------------------------------------------------------

    /** Return 0 if the 4 bytes at {@code off} equal the little-endian {@code atom}, else nonzero. */
    private int str4Ncmp(long off, int atom) {
        // One unaligned native-endian 4-byte load (port of C++ memcpy), matching AtomParsing.
        // The unaligned layout permits non-4-aligned offsets and the native byte order matches
        // the little-endian atom constants on host, exactly as C++ memcpy does.
        return jsonIter.buf().get(ValueLayout.JAVA_INT_UNALIGNED, off) ^ atom;
    }

    ErrorCode startContainer(char startChar) {
        long json;
        if (!isAtStart()) {
            json = jsonIter.peekAt(startPosition);
            if (ubyte(json) != startChar) {
                return ErrorCode.INCORRECT_TYPE;
            }
        } else {
            json = jsonIter.peek(0);
            if (ubyte(json) != startChar) {
                return ErrorCode.INCORRECT_TYPE;
            }
            jsonIter.returnCurrentAndAdvance();
        }
        return ErrorCode.SUCCESS;
    }

    /** Start an object, returning whether it is non-empty. */
    boolean startObject() {
        ErrorCode e = startContainer('{');
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
        return startedObject();
    }

    /** Start a root object (checks the document ends with {@code }}). */
    boolean startRootObject() {
        // Ordered like C++ value_iterator::start_root_object(): the opening-brace gate runs
        // first, so a document whose root is an array reports INCORRECT_TYPE ("Not an object")
        // instead of tripping the '}' end-of-document sentinel inside checkRootObject().
        ErrorCode e = startContainer('{');
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
        e = checkRootObject();
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
        return startedObject();
    }

    ErrorCode checkRootObject() {
        if (!jsonIter.streaming()) {
            if (ubyte(jsonIter.peekLast()) != '}') {
                abandonFatal(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT);
                return ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT;
            }
            // If the last character is } *and* the first gibberish character is '}', ']' or ',',
            // on-demand could accidentally go over: an unclosed inner container reads it as its
            // end or as a separator (issue #1834). Checking balance is a
            // full scan, but it only runs in this edge case where padding starts with one of them.
            int afterEnd = ubyte(jsonIter.peekAt(jsonIter.endPosition()));
            if ((afterEnd == '}' || afterEnd == ']' || afterEnd == ',')
                    && !jsonIter.balanced()) {
                abandonFatal(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT);
                return ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT;
            }
        }
        return ErrorCode.SUCCESS;
    }

    boolean startedObject() {
        if (!isAtContainerStart()) {
            throw new SimdjsonError(ErrorCode.OUT_OF_ORDER_ITERATION);
        }
        // skip_child() relies on a started object beginning with a key: on {"a":{4,...}}
        // entering the object must fail right away, while a string first token is accepted
        // here and its missing colon surfaces on the next access, so the empty-container
        // check costs no extra load for keys.
        long first = jsonIter.peek(0);
        if (ubyte(first) == '"') {
            return true;
        }
        if (ubyte(first) == '}') {
            jsonIter.returnCurrentAndAdvance();
            ErrorCode e = endContainer();
            if (e != ErrorCode.SUCCESS) {
                throw new SimdjsonError(e);
            }
            return false;
        }
        // Upstream additionally reports INCOMPLETE_ARRAY_OR_OBJECT when
        // iterate_allow_incomplete_json cuts the document before its first key; this port has no
        // such API yet, so the tape rejection stands alone.
        jsonIter.abandon();
        throw new SimdjsonError(ErrorCode.TAPE_ERROR);
    }

    /** Start an array, returning whether it is non-empty. */
    boolean startArray() {
        ErrorCode e = startContainer('[');
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
        return startedArray();
    }

    /** Start a root array (checks the document ends with {@code ]}). */
    boolean startRootArray() {
        // Same ordering as C++ value_iterator::start_root_array(): gate on '[' before the ']'
        // end-of-document check, so an object-rooted document reports INCORRECT_TYPE.
        ErrorCode e = startContainer('[');
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
        e = checkRootArray();
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
        return startedArray();
    }

    ErrorCode checkRootArray() {
        if (!jsonIter.streaming()) {
            if (ubyte(jsonIter.peekLast()) != ']') {
                jsonIter.abandon();
                return ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT;
            }
            // Symmetric to checkRootObject(): an unclosed inner array can accidentally read
            // a '}', ']' or ',' in the padding as its end or separator (issue #1834).
            int afterEnd = ubyte(jsonIter.peekAt(jsonIter.endPosition()));
            if ((afterEnd == '}' || afterEnd == ']' || afterEnd == ',')
                    && !jsonIter.balanced()) {
                jsonIter.abandon();
                return ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT;
            }
        }
        return ErrorCode.SUCCESS;
    }

    boolean startedArray() {
        if (!isAtContainerStart()) {
            throw new SimdjsonError(ErrorCode.OUT_OF_ORDER_ITERATION);
        }
        if (ubyte(jsonIter.peek(0)) == ']') {
            jsonIter.returnCurrentAndAdvance();
            ErrorCode e = endContainer();
            if (e != ErrorCode.SUCCESS) {
                throw new SimdjsonError(e);
            }
            return false;
        }
        jsonIter.descendTo(depth + 1);
        return true;
    }

    ErrorCode endContainer() {
        if (depth() > 1 && jsonIter.atEnd()) {
            return ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT;
        }
        jsonIter.ascendTo(depth - 1);
        return ErrorCode.SUCCESS;
    }

    /** Whether there is another element after the current array value. */
    boolean hasNextElement() {
        switch (ubyte(jsonIter.returnCurrentAndAdvance())) {
            case ']':
                ErrorCode e = endContainer();
                if (e != ErrorCode.SUCCESS) {
                    throw new SimdjsonError(e);
                }
                return false;
            case ',':
                jsonIter.descendTo(depth + 1);
                return true;
            default:
                throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
    }

    /** Whether there is another field after the current object value. */
    boolean hasNextField() {
        switch (ubyte(jsonIter.returnCurrentAndAdvance())) {
            case '}':
                ErrorCode e = endContainer();
                if (e != ErrorCode.SUCCESS) {
                    throw new SimdjsonError(e);
                }
                return false;
            case ',':
                return true;
            default:
                throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
    }

    /** Read the object key at the current position, advancing past it (and checking it is a string). */
    RawJsonString fieldKey() {
        long key = jsonIter.returnCurrentAndAdvance();
        if (ubyte(key) != '"') {
            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
        return new RawJsonString(jsonIter.buf(), key + 1);
    }

    /** Expect a colon next, advancing past it and descending into the value. */
    ErrorCode fieldValue() {
        if (ubyte(jsonIter.returnCurrentAndAdvance()) != ':') {
            return ErrorCode.TAPE_ERROR;
        }
        jsonIter.descendTo(depth + 1);
        return ErrorCode.SUCCESS;
    }

    /**
     * Whether {@code actualKey}, the key we just read along with its colon, equals {@code key}.
     * Unlike {@link RawJsonString#unsafeIsEqual(byte[])}, key may hold unescaped quotes: the
     * colon {@code fieldValue()} just checked bounds the match, so a lookup key running past
     * the quote closing the raw key cannot swallow the JSON after it. Port of the C++
     * {@code value_iterator::key_matches}.
     *
     * <p>No compile-time analogue of C++ {@code is_known_free_from_quote} exists here (no
     * constant folding of literal scans in Java), so every needle takes the colon-bounded
     * comparison, which agrees with the plain one whenever the needle holds no quote.
     */
    private boolean keyMatches(RawJsonString actualKey, byte[] key) {
        // The colon we just checked bounds actual_key: peek(-1) is the structural index of
        // that ':' token, whose bytes no match of key against the raw key may run past.
        return actualKey.unsafeIsEqualKey(key, jsonIter.peek(-1));
    }

    /** A child iterator at the next depth. */
    ValueIterator child() {
        return new ValueIterator(jsonIter, depth + 1, jsonIter.position());
    }

    /**
     * Skips the current child, knowing where it starts (port of {@code
     * value_iterator::skip_child(child_start)}): if the iterator is still there the child was
     * not read and only its first token needs classifying; otherwise we are past the start
     * and the partial-read rules apply.
     *
     * @param childStart the structural-index slot where the current element or field value began
     */
    ErrorCode skipChildFrom(int childStart) {
        if (jsonIter.depth() <= depth()) {
            return ErrorCode.SUCCESS;
        }
        if (jsonIter.position() == childStart) {
            return jsonIter.skipValue(depth());
        }
        return jsonIter.skipPartial(depth());
    }

    /**
     * Skips the value of the current field, if it was not read (port of {@code
     * value_iterator::skip_field_child}): when the colon that {@code fieldValue()} checked is the
     * last thing consumed and the iterator sits exactly one level deeper than this object, the
     * value is unread and only its first token decides; otherwise the partial rules apply.
     */
    private ErrorCode skipFieldChild() {
        if (jsonIter.depth() <= depth()) {
            return ErrorCode.SUCCESS;
        }
        if (jsonIter.depth() == depth() + 1 && colonJustChecked()) {
            return jsonIter.skipValue(depth());
        }
        return jsonIter.skipPartial(depth());
    }

    /** Whether the structural token consumed immediately before the cursor is the field's colon. */
    private boolean colonJustChecked() {
        int pos = jsonIter.position();
        return pos > 0 && ubyte(jsonIter.peekAt(pos - 1)) == ':';
    }

    /**
     * Skips the value of a field whose colon was just read (port of {@code
     * value_iterator::skip_field_value}). Where C++ resets the depth so that a later lookup in a
     * parent finds nothing, this backend relies on its established contract instead: a fatal walk
     * error here propagates through the caller's record-walk-error-and-abandon wrapping, which
     * terminates iteration rather than surfacing a C++ result object.
     */
    private ErrorCode skipFieldValue() {
        return jsonIter.skipValue(depth());
    }

    /** The JSON type of this value, without consuming it. */
    JsonType type() {
        long off = peekScalarStart();
        switch (ubyte(off)) {
            case '{':
                return JsonType.OBJECT;
            case '[':
                return JsonType.ARRAY;
            case '"':
                return JsonType.STRING;
            case 'n':
                return JsonType.NULL;
            case 't':
            case 'f':
                return JsonType.BOOLEAN;
            case '-':
            case '0': case '1': case '2': case '3': case '4':
            case '5': case '6': case '7': case '8': case '9':
                return JsonType.NUMBER;
            default:
                return JsonType.UNKNOWN;
        }
    }

    ErrorCode incorrectType() {
        return ErrorCode.INCORRECT_TYPE;
    }

    // ------------------------------------------------------------------
    // Root-aware accessors (used by OnDemandDocument)
    // ------------------------------------------------------------------

    /** The byte offset of the value's first token. */
    long peekStart() {
        return jsonIter.peekAt(startPosition);
    }

    /**
     * Copy this value's raw source, consuming it without building a DOM or decoding scalars.
     * Container boundaries are checked, but this is not a full JSON validation operation.
     */
    String rawJson(boolean containerStarted) {
        if (!jsonIter.isAlive() || (jsonIter.error() != null && jsonIter.error() != ErrorCode.SUCCESS)) {
            throw new SimdjsonError(jsonIter.error() == null
                    ? ErrorCode.OUT_OF_ORDER_ITERATION : jsonIter.error());
        }
        if (startPosition < jsonIter.rootPosition() || startPosition >= jsonIter.endPosition()
                || (!containerStarted && !isAtStart())) {
            throw new SimdjsonError(ErrorCode.OUT_OF_ORDER_ITERATION);
        }
        long start = peekStart();
        int first = ubyte(start);
        int endPosition = startPosition + 1;
        long end;
        if (first == '[' || first == '{') {
            // Walk structural indexes, not input bytes: braces inside strings are not tokens.
            // A stack also rejects mismatched closers without parsing any scalar payloads.
            byte[] closers = new byte[(int) Math.min(32, jsonIter.parser().maxDepth())];
            int nesting = 0;
            end = -1;
            for (int pos = startPosition; pos < jsonIter.endPosition(); pos++) {
                int c = ubyte(jsonIter.peekAt(pos));
                if (c == '[' || c == '{') {
                    // An object span must open like one: C++ raw_json walks fields, so a span
                    // whose first token is not a key or the empty closer, or whose opening key
                    // lacks its colon, errors out (cf. value_iterator::started_object above).
                    // Structural adjacency makes this whitespace-tolerant by construction.
                    if (c == '{' && pos + 1 < jsonIter.endPosition()) {
                        int after = ubyte(jsonIter.peekAt(pos + 1));
                        if (after != '"' && after != '}') {
                            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
                        }
                        if (after == '"' && pos + 2 < jsonIter.endPosition()
                                && ubyte(jsonIter.peekAt(pos + 2)) != ':') {
                            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
                        }
                    }
                    if (depth + nesting > jsonIter.parser().maxDepth()) {
                        throw new SimdjsonError(ErrorCode.DEPTH_ERROR);
                    }
                    if (nesting == closers.length) {
                        closers = java.util.Arrays.copyOf(closers, Math.max(1, nesting * 2));
                    }
                    closers[nesting++] = (byte) (c == '[' ? ']' : '}');
                } else if (c == ']' || c == '}') {
                    if (nesting == 0 || closers[--nesting] != c) {
                        throw new SimdjsonError(ErrorCode.TAPE_ERROR);
                    }
                    if (nesting == 0) {
                        endPosition = pos + 1;
                        end = jsonIter.peekAt(pos) + 1;
                        break;
                    }
                }
            }
            if (end < 0) {
                throw new SimdjsonError(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT);
            }
        } else {
            if (type() == JsonType.UNKNOWN) {
                throw new SimdjsonError(ErrorCode.TAPE_ERROR);
            }
            long limit = start + (isRootValue() ? peekRootLength() : peekStartLength());
            end = start;
            if (first == '"') {
                boolean escaped = false;
                for (end = start + 1; end < limit; end++) {
                    int c = ubyte(end);
                    if (c == '"' && !escaped) {
                        end++;
                        break;
                    }
                    escaped = c == '\\' && !escaped;
                }
            } else {
                while (end < limit) {
                    int c = ubyte(end);
                    // Stream separators may have been removed from the structural index.
                    if (c == ' ' || c == '\t' || c == '\r' || c == '\n'
                            || c == ',' || c == 0x1e || c == ']' || c == '}') {
                        break;
                    }
                    end++;
                }
            }
        }
        if (jsonIter.position() > endPosition) {
            throw new SimdjsonError(ErrorCode.OUT_OF_ORDER_ITERATION);
        }
        if (isRootValue() && !jsonIter.streaming() && endPosition != jsonIter.endPosition()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        byte[] bytes = new byte[Math.toIntExact(end - start)];
        MemorySegment.copy(jsonIter.buf(), BYTE, start, bytes, 0, bytes.length);
        jsonIter.setPosition(endPosition);
        jsonIter.ascendTo(depth - 1);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** The maximum length of the root token at this value's start. */
    long peekRootLength() {
        return jsonIter.peekRootLength(startPosition);
    }

    /** The maximum length of this value's start token. */
    long peekStartLength() {
        return jsonIter.peekLength(startPosition);
    }

    /**
     * Copy up to {@code n} bytes of the value starting at {@code start}, padding with spaces.
     *
     * <p>Trailing white space never counts toward {@code maxLen}. A trailing comma or record
     * separator (0x1E) is dropped <em>only inside a document stream</em>: there stage 1 omits
     * the separator between records, so it lingers inside the root span and would poison
     * number parsing — an RS sitting on the digits is not a valid number finisher either way,
     * so outside a stream it must make the parse fail
     * rather than be silently trimmed. (Upstream also exempts iterate_allow_incomplete_json from
     * the separator drop; that experimental API does not exist in this port.) Quotes and other
     * characters always stay part of the token (the {@code *_in_string} root buffers are sized
     * for the enclosing quotes).
     *
     * <p>The C++ callers declare the buffer as {@code uint8_t tmpbuf[N+1]} where the extra byte
     * carries the NUL terminator; number parsing additionally reads ahead in 8-byte blocks
     * ({@code is_made_of_eight_digits_fast}) and 4-byte blocks, so the returned array must have
     * room past the {@code n} meaningful bytes. Allocating {@code n + SIMDJSON_PADDING} keeps
     * those look-aheads in bounds, and the extra bytes are spaces (neither digit nor structural),
     * so parsing observes the same terminator the C++ buffer provides.
     */
    byte[] copyToBuffer(long start, long maxLen, int n) {
        // This function is not expected to be called in performance-sensitive settings.
        boolean inStream = jsonIter.streaming();
        while (maxLen > 0) {
            int last = Byte.toUnsignedInt(jsonIter.buf().get(BYTE, start + maxLen - 1));
            boolean separator = inStream && (last == ',' || last == 0x1e);
            if (last != ' ' && last != '\t' && last != '\n' && last != '\r'
                    && !separator) {
                break;
            }
            maxLen--;
        }
        if (n < maxLen || n == 0) {
            return null;
        }
        byte[] tmp = new byte[n + SimdjsonConstants.SIMDJSON_PADDING];
        MemorySegment src = jsonIter.buf();
        java.util.Arrays.fill(tmp, (byte) ' ');
        MemorySegment.copy(src, BYTE, start, tmp, 0, (int) maxLen);
        return tmp;
    }

    long getRootUint64(boolean checkTrailing) {
        byte[] tmp = copyToBuffer(peekScalarStart(), peekRootLength(), 20 + 1);
        checkRootBuffer(tmp);
        long result = NumberParsing.parseUnsigned(MemorySegment.ofArray(tmp), 0);
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return result;
    }

    long getRootInt64(boolean checkTrailing) {
        byte[] tmp = copyToBuffer(peekScalarStart(), peekRootLength(), 20 + 1);
        checkRootBuffer(tmp);
        long result = NumberParsing.parseInteger(MemorySegment.ofArray(tmp), 0);
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return result;
    }

    double getRootDouble(boolean checkTrailing) {
        byte[] tmp = copyToBuffer(peekScalarStart(), peekRootLength(), 1074 + 8 + 1);
        checkRootBuffer(tmp);
        double result = NumberParsing.parseDouble(MemorySegment.ofArray(tmp), 0);
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return result;
    }

    double getRootDoubleInString(boolean checkTrailing) {
        byte[] tmp = copyToBuffer(peekScalarStart(), peekRootLength(), 1074 + 8 + 1 + 1);
        checkRootBuffer(tmp);
        double result = NumberParsing.parseDoubleInString(MemorySegment.ofArray(tmp), 0);
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return result;
    }

    long getRootUint64InString(boolean checkTrailing) {
        byte[] tmp = copyToBuffer(peekScalarStart(), peekRootLength(), 20 + 1 + 1);
        checkRootBuffer(tmp);
        long result = NumberParsing.parseUnsignedInString(MemorySegment.ofArray(tmp), 0);
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return result;
    }

    long getRootInt64InString(boolean checkTrailing) {
        byte[] tmp = copyToBuffer(peekScalarStart(), peekRootLength(), 20 + 1 + 1);
        checkRootBuffer(tmp);
        long result = NumberParsing.parseIntegerInString(MemorySegment.ofArray(tmp), 0);
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return result;
    }

    private void checkRootBuffer(byte[] tmp) {
        if (tmp == null) {
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
    }

    String getRootWobblyString(boolean checkTrailing) {
        RawJsonString raw = getRootRawJsonString(checkTrailing);
        return unescapeWobbly(raw);
    }

    boolean getRootBool(boolean checkTrailing) {
        long maxLen = peekRootLength();
        long off = peekScalarStart();
        boolean valueTrue = maxLen >= 4 && str4Ncmp(off, ATOM_TRUE) == 0
                && (maxLen == 4 || isStructuralOrWhitespace(off + 4));
        // Mirrors C++ value_iterator::get_root_bool: str4ncmp(json, "false") only looks at the
        // first four bytes, so "fals" must be validated together with json[4] == 'e'; otherwise
        // invalid tokens such as "falsx" or "palse" would be accepted as false.
        boolean valueFalse = maxLen >= 5 && str4Ncmp(off, ATOM_FALS) == 0 && ubyte(off + 4) == 'e'
                && (maxLen == 5 || isStructuralOrWhitespace(off + 5));
        if (!valueTrue && !valueFalse) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return valueTrue;
    }

    boolean isRootNull(boolean checkTrailing) {
        long maxLen = peekRootLength();
        long off = peekScalarStart();
        boolean resultVal = maxLen >= 4 && str4Ncmp(off, ATOM_NULL) == 0
                && (maxLen == 4 || isStructuralOrWhitespace(off + 4));
        if (resultVal) {
            if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
                throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
            }
            advanceScalar();
        } else if (ubyte(off) == 'n') {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        return resultVal;
    }

    RawJsonString getRootRawJsonString(boolean checkTrailing) {
        long json = peekScalarStart();
        if (ubyte(json) != '"') {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        }
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return new RawJsonString(jsonIter.buf(), json + 1);
    }

    String getRootString(boolean checkTrailing, boolean allowReplacement) {
        RawJsonString raw = getRootRawJsonString(checkTrailing);
        return unescape(raw, allowReplacement);
    }

    NumberType getRootNumberType(boolean checkTrailing) {
        byte[] tmp = copyToBuffer(peekScalarStart(), peekRootLength(), 1074 + 8 + 1);
        if (tmp == null) {
            if (NumberParsing.checkIfInteger(jsonIter.buf(), peekScalarStart(), peekRootLength())) {
                if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
                    throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
                }
                return NumberType.BIG_INTEGER;
            }
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        NumberType answer = NumberParsing.getNumberType(MemorySegment.ofArray(tmp), 0);
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        return answer;
    }

    /**
     * Parse this (root) value as a dynamically-typed number in a single pass, mirroring C++
     * {@code value_iterator::get_root_number}: copy the scalar into a padded buffer and fill an
     * {@link OnDemandNumber} via {@code numberparsing::parse_number} (which determines the type
     * and the value together). An oversized big-integer token returns {@link ErrorCode#BIGINT_ERROR}.
     */
    OnDemandNumber getRootNumber(boolean checkTrailing) {
        byte[] tmp = copyToBuffer(peekScalarStart(), peekRootLength(), 1074 + 8 + 1);
        if (tmp == null) {
            // The buffer was too small; it can only be an (oversized) big integer or garbage.
            if (NumberParsing.checkIfInteger(jsonIter.buf(), peekScalarStart(), peekRootLength())) {
                if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
                    throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
                }
                throw new SimdjsonError(ErrorCode.BIGINT_ERROR);
            }
            throw new SimdjsonError(ErrorCode.NUMBER_ERROR);
        }
        OnDemandNumber num = new OnDemandNumber();
        ErrorCode error = NumberParsing.parseNumber(MemorySegment.ofArray(tmp), 0, num);
        if (error != ErrorCode.SUCCESS) {
            throw new SimdjsonError(error);
        }
        if (checkTrailing && !jsonIter.streaming() && !jsonIter.isSingleToken()) {
            throw new SimdjsonError(ErrorCode.TRAILING_CONTENT);
        }
        advanceScalar();
        return num;
    }

    /**
     * Look up a field by name in order ({@code find_field_raw}). Fields must be accessed in
     * the order they appear; returns {@code true} and leaves the iterator pointing at the
     * matching value if found, {@code false} if the key is absent.
     */
    boolean findFieldRaw(byte[] key) {
        try {
            return findFieldRawImpl(key);
        } catch (SimdjsonError ex) {
            // Fatal walk errors poison later lookups: remember the code (report_error) so
            // that rewinding and re-walking an abandoned iterator can report it.
            recordWalkError(ex.error());
            abandon();
            throw ex;
        }
    }

    private boolean findFieldRawImpl(byte[] key) {
        ErrorCode error;
        boolean hasValue;

        if (atFirstField()) {
            hasValue = true;
        } else if (!isOpen()) {
            return false;
        } else {
            error = skipFieldChild();
            if (error != ErrorCode.SUCCESS) {
                throw new SimdjsonError(error);
            }
            hasValue = hasNextField();
        }
        while (hasValue) {
            RawJsonString actualKey = fieldKey();
            error = fieldValue();
            if (error != ErrorCode.SUCCESS) {
                throw new SimdjsonError(error);
            }
            if (keyMatches(actualKey, key)) {
                return true;
            }
            // No match: skip the value and see if , or } is next.
            error = skipFieldValue();
            if (error != ErrorCode.SUCCESS) {
                throw new SimdjsonError(error);
            }
            hasValue = hasNextField();
        }
        return false;
    }

    /**
     * Look up a field by name without regard to key order
     * ({@code find_field_unordered_raw}). If not found forward, it scans the rest from the
     * beginning.
     */
    boolean findFieldUnorderedRaw(byte[] key) {
        try {
            return findFieldUnorderedRawImpl(key);
        } catch (SimdjsonError ex) {
            // Fatal walk errors poison later lookups: remember the code (report_error) so
            // that rewinding and re-walking an abandoned iterator can report it.
            recordWalkError(ex.error());
            abandon();
            throw ex;
        }
    }

    private boolean findFieldUnorderedRawImpl(byte[] key) {
        ErrorCode error;
        boolean hasValue;

        int searchStart = jsonIter.position();
        boolean atFirst = atFirstField();

        if (atFirst) {
            hasValue = true;
        } else if (!isOpen()) {
            hasValue = resetObject();
            atFirst = true;
        } else {
            error = skipFieldChild();
            if (error != ErrorCode.SUCCESS) {
                throw new SimdjsonError(error);
            }
            searchStart = jsonIter.position();
            hasValue = hasNextField();
        }

        while (hasValue) {
            RawJsonString actualKey = fieldKey();
            error = fieldValue();
            if (error != ErrorCode.SUCCESS) {
                throw new SimdjsonError(error);
            }
            if (keyMatches(actualKey, key)) {
                return true;
            }
            error = skipFieldValue();
            if (error != ErrorCode.SUCCESS) {
                throw new SimdjsonError(error);
            }
            hasValue = hasNextField();
        }
        if (atFirst) {
            return false;
        }

        // Search the rest of the fields from the beginning.
        hasValue = resetObject();
        while (true) {
            RawJsonString actualKey = fieldKey();
            error = fieldValue();
            if (error != ErrorCode.SUCCESS) {
                throw new SimdjsonError(error);
            }
            if (keyMatches(actualKey, key)) {
                return true;
            }
            error = skipFieldValue();
            if (error != ErrorCode.SUCCESS) {
                throw new SimdjsonError(error);
            }
            if (jsonIter.position() == searchStart) {
                return false;
            }
            hasValue = hasNextField();
        }
    }

    // ------------------------------------------------------------------
    // Reset helpers (used by array/object counting)
    // ------------------------------------------------------------------

    /** Reset an array: move to the container start and re-run {@code started_array}. */
    boolean resetArray() {
        if (error() != null) {
            throw new SimdjsonError(error());
        }
        moveAtContainerStart();
        return startedArray();
    }

    /** Reset an object: move to the container start and re-run {@code started_object}. */
    boolean resetObject() {
        if (error() != null) {
            throw new SimdjsonError(error());
        }
        moveAtContainerStart();
        return startedObject();
    }

    /**
     * Move the live iterator directly to the given position and depth, without validating against
     * per-depth container-start bookkeeping. Port of {@code value_iterator::reenter_at}, used to
     * restore a snapshot captured by {@code get_current_position()} (a mid-container position that
     * is not necessarily a container's own start).
     */
    void reenterAt(int position, int newDepth) {
        jsonIter.setDepth(newDepth);
        jsonIter.setPosition(position);
    }

    /**
     * The underlying iterator's live depth (as opposed to this value's own depth). Port of
     * {@code json_iterator::depth()}; used by {@code object::get_current_position()}.
     */
    int liveDepth() {
        return jsonIter.depth();
    }
}