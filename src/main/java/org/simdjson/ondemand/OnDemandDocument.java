package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Iterator;

/**
 * A JSON document from the on-demand API.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::document}
 * ({@code generic/ondemand/document.h}, {@code document-inl.h}). It holds the
 * {@link JsonIterator} and is the root through which all values, arrays and objects are
 * accessed. Keep the document (and the parser and input buffer) alive during iteration. Only
 * one iteration may happen at a time per parser.
 */
public final class OnDemandDocument {

    /**
     * Return the complete raw JSON source of this document and consume it (trimmed).
     *
     * <p>Mirrors the C++ free function {@code simdjson::to_json_string(document)}: {@link #rawJson()}
     * followed by {@code trim}.
     *
     * @return the trimmed raw JSON text
     */
    public String toJsonString() {
        return org.simdjson.internal.JsonFormatUtils.trim(rawJson());
    }

    private JsonIterator iter;

    /**
     * Create a new invalid document.
     */
    public OnDemandDocument() {
        this.iter = null;
    }

    OnDemandDocument(JsonIterator iter) {
        this.iter = iter;
    }

    static OnDemandDocument start(JsonIterator iter) {
        return new OnDemandDocument(iter);
    }

    /**
     * Re-anchor this document to a new iterator (used by the document stream when moving to a
     * new batch). Package-private: this invalidates any previously retrieved values.
     */
    void reanchor(JsonIterator iter) {
        this.iter = iter;
    }

    /**
     * The current iterator (package-private, invalid when {@code null}).
     */
    JsonIterator iter() {
        return iter;
    }

    private JsonIterator iterOrThrow() {
        if (iter == null) {
            throw new IllegalStateException("OnDemandDocument is invalid");
        }
        return iter;
    }

    /**
     * The document as an array.
     */
    public OnDemandArray getArray() {
        ValueIterator v = getRootValueIterator();
        return OnDemandArray.startRoot(v);
    }

    /**
     * The document as an object.
     */
    public OnDemandObject getObject() {
        ValueIterator v = getRootValueIterator();
        return OnDemandObject.startRoot(v);
    }

    /**
     * The document as a dynamic value (only if it is an array or object).
     */
    public OnDemandValue getValue() {
        JsonIterator j = iterOrThrow();
        if (!j.atRoot()) {
            throw new SimdjsonError(ErrorCode.OUT_OF_ORDER_ITERATION);
        }
        switch (j.byteAt(j.peek(0))) {
            case '[': {
                ValueIterator v = getRootValueIterator();
                ErrorCode e = v.checkRootArray();
                if (e != ErrorCode.SUCCESS) {
                    throw new SimdjsonError(e);
                }
                return new OnDemandValue(v);
            }
            case '{': {
                ValueIterator v = getRootValueIterator();
                ErrorCode e = v.checkRootObject();
                if (e != ErrorCode.SUCCESS) {
                    throw new SimdjsonError(e);
                }
                return new OnDemandValue(v);
            }
            default:
                throw new SimdjsonError(ErrorCode.SCALAR_DOCUMENT_AS_VALUE);
        }
    }

    private ValueIterator getRootValueIterator() {
        return new ValueIterator(iterOrThrow(), 1, iterOrThrow().rootPosition());
    }

    // ------------------------------------------------------------------
    // Scalars
    // ------------------------------------------------------------------

    /**
     * The document as an unsigned 64-bit integer (raw {@code long} bit pattern).
     */
    public long getUint64() {
        return getRootValueIterator().getRootUint64(true);
    }

    /**
     * The document as a signed 64-bit integer.
     */
    public long getInt64() {
        return getRootValueIterator().getRootInt64(true);
    }

    /**
     * The document as a 32-bit unsigned integer.
     */
    public int getUint32() {
        long v = getUint64();
        if ((v & 0xFFFFFFFF00000000L) != 0) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (int) v;
    }

    /**
     * The document as a 32-bit signed integer.
     */
    public int getInt32() {
        long v = getInt64();
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (int) v;
    }

    /**
     * The document as a 16-bit unsigned integer.
     */
    public int getUint16() {
        long v = getUint64();
        if (Long.compareUnsigned(v, 0xFFFFL) > 0) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (int) v;
    }

    /**
     * The document as a 16-bit signed integer.
     */
    public short getInt16() {
        long v = getInt64();
        if (v < Short.MIN_VALUE || v > Short.MAX_VALUE) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (short) v;
    }

    /**
     * The document as an 8-bit unsigned integer.
     */
    public int getUint8() {
        long v = getUint64();
        if (Long.compareUnsigned(v, 0xFFL) > 0) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (int) v;
    }

    /**
     * The document as an 8-bit signed integer.
     */
    public byte getInt8() {
        long v = getInt64();
        if (v < Byte.MIN_VALUE || v > Byte.MAX_VALUE) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (byte) v;
    }

    /**
     * The document as a {@code float} (binary32); parses as binary64 and narrows once (Java has no
     * direct binary32 decimal parser).
     */
    public float getFloat() {
        return (float) getDouble();
    }

    /**
     * The document as a {@code float}.
     */
    public float getFloat32() {
        return getFloat();
    }

    /**
     * The document as a double.
     */
    public double getDouble() {
        return getRootValueIterator().getRootDouble(true);
    }

    /**
     * The document (a string containing a number, e.g. {@code "1234"}) as an unsigned 64-bit
     * integer (raw {@code long} bit pattern).
     */
    public long getUint64InString() {
        return getRootValueIterator().getRootUint64InString(true);
    }

    /**
     * The document (a string containing a number) as a signed 64-bit integer.
     */
    public long getInt64InString() {
        return getRootValueIterator().getRootInt64InString(true);
    }

    /**
     * The document (a string containing a number) as a double.
     */
    public double getDoubleInString() {
        return getRootValueIterator().getRootDoubleInString(true);
    }

    /**
     * The document (a string containing a number) as a {@code float}; parses as binary64 and
     * narrows once.
     */
    public float getFloatInString() {
        return (float) getDoubleInString();
    }

    /**
     * The document as a "wobbly" string (may not be valid UTF-8).
     */
    public String getWobblyString() {
        return getRootValueIterator().getRootWobblyString(true);
    }

    /**
     * The document as a string.
     */
    public String getString(boolean allowReplacement) {
        return getRootValueIterator().getRootString(true, allowReplacement);
    }

    /**
     * The document as a string.
     */
    public String getString() {
        return getString(false);
    }

    /**
     * The document as a raw JSON string.
     */
    public RawJsonString getRawJsonString() {
        return getRootValueIterator().getRootRawJsonString(true);
    }

    /**
     * The document as a boolean.
     */
    public boolean getBool() {
        return getRootValueIterator().getRootBool(true);
    }

    /**
     * Whether the document is {@code null}. If it is, it is consumed.
     */
    public boolean isNull() {
        return getRootValueIterator().isRootNull(true);
    }

    // ------------------------------------------------------------------
    // Type / introspection
    // ------------------------------------------------------------------

    /**
     * The document's type.
     */
    public JsonType type() {
        return getRootValueIterator().type();
    }

    /**
     * Whether the document is a scalar.
     */
    public boolean isScalar() {
        JsonType t = type();
        return !(t == JsonType.ARRAY || t == JsonType.OBJECT);
    }

    /**
     * Whether the document is a string.
     */
    public boolean isString() {
        return type() == JsonType.STRING;
    }

    /**
     * Whether the document is a negative number.
     */
    public boolean isNegative() {
        return getRootValueIterator().isNegative();
    }

    /**
     * Whether the document is an integer.
     */
    public boolean isInteger() {
        return getRootValueIterator().isInteger();
    }

    /**
     * The document's number type.
     */
    public NumberType getNumberType() {
        return getRootValueIterator().getNumberType();
    }

    /**
     * The document as a dynamically-typed number.
     */
    public OnDemandNumber getNumber() {
        return getRootValueIterator().getRootNumber(true);
    }

    // ------------------------------------------------------------------
    // Aggregates / navigation
    // ------------------------------------------------------------------

    /**
     * Count the number of elements if the document is an array.
     */
    public long countElements() {
        OnDemandArray a = getArray();
        long answer = a.countElements();
        if (answer >= 0) {
            rewind();
        }
        return answer;
    }

    /**
     * Count the number of fields if the document is an object.
     */
    public long countFields() {
        OnDemandObject o = getObject();
        long answer = o.countFields();
        if (answer >= 0) {
            rewind();
        }
        return answer;
    }

    /**
     * Deserialize the whole document into a Java object using the given {@link Deserializer}.
     *
     * <p>Mirrors the C++ {@code document::get<T>()} deserialization path. The document root is
     * deserialized directly (an object deserializes to a record/POJO, an array to a collection, and
     * a scalar root to the matching built-in type), using the root value iterator.
     *
     * @param deserializer the deserializer to apply
     * @return the deserialized object
     * @throws SimdjsonError if the document cannot be deserialized
     */
    public <T> T deserialize(Deserializer<T> deserializer) {
        return new OnDemandValue(getRootValueIterator()).deserialize(deserializer);
    }

    /**
     * Look up a field by name on the root object (order-insensitive).
     */
    public OnDemandValue atKey(String key) {
        return startOrResumeObject().atKey(key);
    }

    /**
     * Look up a field by name on the root object, in order.
     */
    public OnDemandValue findField(String key) {
        return startOrResumeObject().findField(key);
    }

    /**
     * Look up a field by name on the root object, unordered.
     */
    public OnDemandValue findFieldUnordered(String key) {
        return startOrResumeObject().findFieldUnordered(key);
    }

    private OnDemandObject startOrResumeObject() {
        if (iterOrThrow().atRoot()) {
            return getObject();
        }
        return OnDemandObject.resume(getRootValueIterator());
    }

    /**
     * Get the value at the given index of the root array.
     */
    public OnDemandValue at(long index) {
        return getArray().at(index);
    }

    /**
     * An iterator over the root array's elements.
     */
    public Iterator<OnDemandValue> iterateArray() {
        return getArray().iterator();
    }

    /**
     * Get the value associated with the given RFC 6901 JSON pointer. Rewinds the document
     * between calls.
     *
     * <p>Port of {@code document::at_pointer}. The empty pointer returns the document root
     * (or {@link ErrorCode#SCALAR_DOCUMENT_AS_VALUE} for a scalar); key matching does not
     * unescape keys. After a fatal error abandoned the document, the lookup reports that
     * error: the document can no longer be rewound and walked again.
     *
     * @param jsonPointer the RFC 6901 JSON pointer
     * @return the pointed-to value
     * @throws SimdjsonError if the value cannot be resolved, or carries the fatal error
     *         (e.g., {@link ErrorCode#TAPE_ERROR}) that ended an earlier call
     */
    public OnDemandValue atPointer(String jsonPointer) {
        tryRewind();
        if (jsonPointer.isEmpty()) {
            return getValue();
        }
        JsonType t = type();
        switch (t) {
            case ARRAY:
                return getArray().atPointer(jsonPointer);
            case OBJECT:
                return getObject().atPointer(jsonPointer);
            default:
                throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
    }

    /**
     * Get the value associated with the given JSONPath expression. Rewinds the document
     * between calls.
     *
     * <p>After a fatal error abandoned the document, the lookup reports that error instead of
     * walking the abandoned iterator again.
     *
     * @param jsonPath the JSONPath expression
     * @return the pointed-to value
     * @throws SimdjsonError if the path is invalid, or carries the fatal error (e.g.,
     *         {@link ErrorCode#TAPE_ERROR}) that ended an earlier call
     */
    public OnDemandValue atPath(String jsonPath) {
        tryRewind();
        // The empty path and the root selector both address the whole document
        // (C++ document::at_path).
        if (jsonPath.isEmpty() || jsonPath.equals("$")) {
            return getValue();
        }
        JsonType t = type();
        switch (t) {
            case ARRAY:
                return getArray().atPath(jsonPath);
            case OBJECT:
                return getObject().atPath(jsonPath);
            default:
                throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
    }

    /**
     * Reset the iterator to the beginning of the document, as if freshly created. This
     * invalidates all previously created values, arrays and objects. A document that is no
     * longer alive (see {@link #isAlive()}) cannot be rewound: it is left as it is.
     */
    public void rewind() {
        iterOrThrow().rewind();
    }

    /**
     * Rewind for the lookups that walk the whole document from its start ({@code at_pointer},
     * {@code at_path}). Unlike {@link #rewind()}, an abandoned document cannot be walked
     * again: its fatal error is reported instead. Mirrors {@code SIMDJSON_TRY(iter.rewind())}.
     */
    private void tryRewind() {
        ErrorCode e = iterOrThrow().rewind();
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
    }

    /**
     * Whether this document has been fully parsed (iterator at the end).
     */
    public boolean atEnd() {
        return iterOrThrow().atEnd();
    }

    /**
     * Whether the document iterator is still alive.
     */
    public boolean isAlive() {
        return iterOrThrow().isAlive();
    }

    /**
     * The current depth in the document.
     */
    public int currentDepth() {
        return iterOrThrow().depth();
    }

    /**
     * The current location (byte offset) in the document.
     */
    public long currentLocation() {
        return iterOrThrow().peekCurrent();
    }

    /**
     * The raw JSON token of the whole document.
     */
    public String rawJsonToken() {
        ValueIterator v = getRootValueIterator();
        long start = v.peekStart();
        long len = v.peekRootLength();
        byte[] bytes = new byte[(int) len];
        MemorySegment.copy(iterOrThrow().buf(), ValueLayout.JAVA_BYTE, start, bytes, 0, (int) len);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Consume the whole document and return it as the raw JSON text it was parsed from.
     *
     * <p>Port of {@code document::raw_json()}: consumes the document (invalidating any values)
     * and returns the exact bytes of the JSON document as a string. It starts at the first byte
     * of the document and ends at its last byte: it does not include the white space that
     * follows the document, nor, in a document_stream, the separators or the documents that
     * follow it.
     *
     * @return the raw JSON document text
     * @throws SimdjsonError if the document cannot be consumed
     */
    public String rawJson() {
        ValueIterator v = getRootValueIterator();
        long start = v.peekStart();
        ErrorCode e = consume();
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
        // Mirror of C++ document::raw_json(): after consume() the iterator points at the token
        // after the document. In a document_stream that is the next document, past white space
        // and separators, or the end of the input when a truncated document follows; we end on
        // the last byte of this document instead.
        JsonIterator j = iterOrThrow();
        MemorySegment in = j.buf();
        long end;
        int first = in.get(ValueLayout.JAVA_BYTE, start) & 0xff;
        if (first == '{' || first == '[') {
            // The last token consumed is the closing brace or bracket: end on it rather than
            // on the next token, which may follow white space.
            end = structuralOffset(j.position() - 1) + 1;
        } else {
            // A scalar is a single token: a string ends at its closing quote, anything else at
            // the first white space, structural character, quote, RS (0x1E) or NUL.
            long nextToken = j.peekCurrent();
            end = start + 1;
            if (first == '"') {
                while (end < nextToken) {
                    int c = in.get(ValueLayout.JAVA_BYTE, end++) & 0xff;
                    if (c == '\\') {
                        end++;
                    } else if (c == '"') {
                        break;
                    }
                }
                if (end > nextToken) {
                    end = nextToken;
                }
            } else {
                while (end < nextToken) {
                    int c = in.get(ValueLayout.JAVA_BYTE, end) & 0xff;
                    if (org.simdjson.internal.JsonCharUtilsTables.structural_or_whitespace[c]
                            || c == '"' || c == 0x1E || c == 0) {
                        break;
                    }
                    end++;
                }
            }
        }
        int len = (int) (end - start);
        if (len < 0) {
            throw new SimdjsonError(ErrorCode.UNEXPECTED_ERROR);
        }
        byte[] bytes = new byte[len];
        MemorySegment.copy(in, ValueLayout.JAVA_BYTE, start, bytes, 0, len);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** The byte offset stored in the structural-index slot {@code position}, as {@code token.peek(delta)} does. */
    private long structuralOffset(int position) {
        return iterOrThrow().parser().implementation().structuralIndexes()
                .get(ValueLayout.JAVA_INT_UNALIGNED, (long) position * 4) & 0xffffffffL;
    }

    /**
     * Consume the whole document ({@code document::consume}). For a scalar root this advances
     * past its single token; for a container it skips all child tokens to the end.
     */
    private ErrorCode consume() {
        boolean scalar = isScalar();
        JsonIterator j = iterOrThrow();
        if (scalar) {
            // Step over the scalar and leave depth 0, as skipChild() does: otherwise a
            // document_stream takes the next document as the rest of this one. At depth 0 the
            // scalar has already been consumed (e.g., by getInt64()), so do not advance again.
            if (j.depth() > 0) {
                j.returnCurrentAndAdvance();
                j.ascendTo(0);
            }
            return ErrorCode.SUCCESS;
        }
        ErrorCode e = j.skipChild(0);
        if (e != ErrorCode.SUCCESS) {
            j.abandon();
        }
        return e;
    }
}