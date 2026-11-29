package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.JsonFormatUtils;
import org.simdjson.internal.JsonPointerUtil;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * An ephemeral JSON value returned during on-demand iteration. It is only valid for as long as
 * you do not access more data in the JSON document.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::value}
 * ({@code generic/ondemand/value.h}, {@code value-inl.h}). Retrieve a value with a {@code get*}
 * method, check its kind, or navigate into arrays/objects.
 *
 * <p>Each typed access returns the value and throws a {@link SimdjsonError} (which
 * carries the {@link ErrorCode}) on failure, so the hot path allocates nothing.
 */
public record OnDemandValue(ValueIterator iter) {

    /**
     * Create a new invalid value.
     *
     * @return an invalid value, with {@link #iter()} {@code null}
     */
    public static OnDemandValue invalid() {
        return new OnDemandValue(null);
    }

    /**
     * Return this value's raw JSON source (a view into the input) and consume it.
     *
     * <p>Port of the C++ {@code ondemand::value::raw_json()}: arrays and objects return their
     * whole raw source, every other value returns its raw token. Original interior whitespace,
     * escapes and number spelling are preserved; only enclosing JSON whitespace is not
     * necessarily removed (callers trim). This lazy operation checks container boundaries but
     * does not validate scalar contents or container grammar.
     *
     * @return the raw JSON text, copied independently of the parser's input buffer
     */
    public String rawJson() {
        JsonType t = type();
        switch (t) {
            case ARRAY:
                return getArray().rawJson();
            case OBJECT:
                return getObject().rawJson();
            default:
                // C++ value::raw_json() returns raw_json_token() for scalars, a non-consuming
                // peek (iter.peek_start()), unlike the consuming array/object branches.
                return rawJsonToken();
        }
    }

    /**
     * Return the complete raw JSON source of this value and consume it (trimmed).
     *
     * <p>Mirrors the C++ free function {@code simdjson::to_json_string(value)}: {@link #rawJson()}
     * followed by {@code trim}.
     *
     * @return the trimmed raw JSON text
     */
    public String toJsonString() {
        return JsonFormatUtils.trim(rawJson());
    }

    private ValueIterator iterOrThrow() {
        if (iter == null) {
            throw new IllegalStateException("OnDemandValue is invalid");
        }
        return iter;
    }

    // ------------------------------------------------------------------
    // Type / introspection
    // ------------------------------------------------------------------

    /**
     * The type of this JSON value. It does not validate or consume the value.
     *
     * @return the {@link JsonType}
     */
    public JsonType type() {
        return iterOrThrow().type();
    }

    /**
     * Whether this value is a scalar (string, number, null, Boolean), i.e. not an array/object.
     */
    public boolean isScalar() {
        JsonType t = type();
        return !(t == JsonType.ARRAY || t == JsonType.OBJECT);
    }

    /**
     * Whether this value is a string.
     */
    public boolean isString() {
        return type() == JsonType.STRING;
    }

    /**
     * Whether this value is a negative number.
     */
    public boolean isNegative() {
        return iterOrThrow().isNegative();
    }

    /**
     * Whether this value is an integer number.
     */
    public boolean isInteger() {
        return iterOrThrow().isInteger();
    }

    /**
     * Determine the number type as quickly as possible, without fully parsing the number.
     */
    public NumberType getNumberType() {
        return iterOrThrow().getNumberType();
    }

    /**
     * This value as a dynamically-typed {@link OnDemandNumber}.
     */
    public OnDemandNumber getNumber() {
        return iterOrThrow().getNumber();
    }

    // ------------------------------------------------------------------
    // Containers
    // ------------------------------------------------------------------

    /**
     * Cast this value to an array.
     *
     * @return an iterable array
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if not an array
     */
    public OnDemandArray getArray() {
        return OnDemandArray.start(iterOrThrow());
    }

    /**
     * Cast this value to an object.
     *
     * @return an object to look up or iterate
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if not an object
     */
    public OnDemandObject getObject() {
        return OnDemandObject.start(iterOrThrow());
    }

    // ------------------------------------------------------------------
    // Scalars
    // ------------------------------------------------------------------

    /**
     * This value as an unsigned 64-bit integer (raw {@code long} bit pattern).
     */
    public long getUint64() {
        return iterOrThrow().getUint64();
    }

    /**
     * This value (inside a string) as an unsigned 64-bit integer.
     */
    public long getUint64InString() {
        return iterOrThrow().getUint64InString();
    }

    /**
     * This value as a signed 64-bit integer.
     */
    public long getInt64() {
        return iterOrThrow().getInt64();
    }

    /**
     * This value (inside a string) as a signed 64-bit integer.
     */
    public long getInt64InString() {
        return iterOrThrow().getInt64InString();
    }

    /**
     * This value as a 32-bit unsigned integer.
     *
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#NUMBER_OUT_OF_RANGE} if it does not fit
     */
    public int getUint32() {
        long v = getUint64();
        if ((v & 0xFFFFFFFF00000000L) != 0) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (int) v;
    }

    /**
     * This value as a 32-bit signed integer.
     *
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#NUMBER_OUT_OF_RANGE} if it does not fit
     */
    public int getInt32() {
        long v = getInt64();
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (int) v;
    }

    /**
     * This value as a 16-bit unsigned integer.
     *
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#NUMBER_OUT_OF_RANGE} if it does not fit
     */
    public int getUint16() {
        long v = getUint64();
        if (Long.compareUnsigned(v, 0xFFFFL) > 0) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (int) v;
    }

    /**
     * This value as a 16-bit signed integer.
     *
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#NUMBER_OUT_OF_RANGE} if it does not fit
     */
    public short getInt16() {
        long v = getInt64();
        if (v < Short.MIN_VALUE || v > Short.MAX_VALUE) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (short) v;
    }

    /**
     * This value as an 8-bit unsigned integer.
     *
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#NUMBER_OUT_OF_RANGE} if it does not fit
     */
    public int getUint8() {
        long v = getUint64();
        if (Long.compareUnsigned(v, 0xFFL) > 0) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (int) v;
    }

    /**
     * This value as an 8-bit signed integer.
     *
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#NUMBER_OUT_OF_RANGE} if it does not fit
     */
    public byte getInt8() {
        long v = getInt64();
        if (v < Byte.MIN_VALUE || v > Byte.MAX_VALUE) {
            throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
        }
        return (byte) v;
    }

    /**
     * This value as a {@code float} (binary32). Java has no direct binary32 decimal parser, so
     * (unlike the C++ {@code value::get_float()}, which rounds decimal to binary32 in one step)
     * this parses the number as binary64 and narrows once. The two agree except for a vanishingly
     * rare double-rounding window near a binary32 midpoint.
     *
     * @return the value
     */
    public float getFloat() {
        return (float) getDouble();
    }

    /**
     * This value as a {@code float}.
     */
    public float getFloat32() {
        return getFloat();
    }

    /**
     * This value as a double.
     */
    public double getDouble() {
        return iterOrThrow().getDouble();
    }

    /**
     * This value (inside a string) as a double.
     */
    public double getDoubleInString() {
        return iterOrThrow().getDoubleInString();
    }

    /**
     * This value (inside a string, e.g. {@code "1.5"}) as a {@code float}. Parses as binary64 and
     * narrows once (see {@link #getFloat()}).
     */
    public float getFloatInString() {
        return (float) getDoubleInString();
    }

    /**
     * This value as a string. The string is guaranteed to be valid UTF-8.
     *
     * @param allowReplacement whether to allow replacement of invalid surrogate pairs
     * @return the unescaped string
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if not a string
     */
    public String getString(boolean allowReplacement) {
        return iterOrThrow().getString(allowReplacement);
    }

    /**
     * This value as a string. The string is guaranteed to be valid UTF-8.
     */
    public String getString() {
        return getString(false);
    }

    /**
     * This value as a "wobbly" string (may not be valid UTF-8).
     */
    public String getWobblyString() {
        return iterOrThrow().getWobblyString();
    }

    /**
     * This value as a raw JSON string (may contain escapes; no unescape performed).
     */
    public RawJsonString getRawJsonString() {
        return iterOrThrow().getRawJsonString();
    }

    /**
     * This value as a boolean.
     */
    public boolean getBool() {
        return iterOrThrow().getBool();
    }

    /**
     * Whether this value is {@code null}. If and only if it is, the value is consumed.
     */
    public boolean isNull() {
        return iterOrThrow().isNull();
    }

    // ------------------------------------------------------------------
    // Record-style convenience accessors (throw on incorrect type)
    // ------------------------------------------------------------------

    /**
     * This value as an array, throwing if it is not an array.
     */
    public OnDemandArray array() {
        return getArray();
    }

    /**
     * This value as an object, throwing if it is not an object.
     */
    public OnDemandObject object() {
        return getObject();
    }

    /**
     * This value as an {@code int} (a range-checked 32-bit read).
     *
     * <p>Delegates to {@link #getInt32()}, which (unlike a raw narrow cast) returns
     * {@link ErrorCode#NUMBER_OUT_OF_RANGE} when the value does not fit in 32 bits,
     * matching C++ {@code value::get_int32()}.
     */
    public int intValue() {
        return getInt32();
    }

    /**
     * This value as a {@code long}.
     */
    public long longValue() {
        return getInt64();
    }

    /**
     * This value as a {@code double}.
     */
    public double doubleValue() {
        return getDouble();
    }

    /**
     * This value as a {@code boolean}.
     */
    public boolean booleanValue() {
        return getBool();
    }

    /**
     * This value as a {@code String}.
     */
    public String stringValue() {
        return getString();
    }

    /**
     * The raw JSON token for this value (a view into the input buffer, including trailing
     * spaces up to the next token or EOF).
     */
    public String rawJsonToken() {
        ValueIterator v = iterOrThrow();
        long start = v.peekStart();
        long len = v.peekStartLength();
        byte[] bytes = new byte[(int) len];
        MemorySegment.copy(v.jsonIter().buf(), ValueLayout.JAVA_BYTE, start, bytes, 0, (int) len);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** The current location (byte offset) in the document. */
    public long currentLocation() {
        return iterOrThrow().jsonIter().peekCurrent();
    }

    /** The current depth in the document. */
    public int currentDepth() {
        return iterOrThrow().jsonIter().depth();
    }

    // ------------------------------------------------------------------
    // Deserialization
    // ------------------------------------------------------------------

    /**
     * Deserialize this value into a Java object using the given {@link Deserializer}.
     *
     * <p>This is the Java analogue of the C++ {@code value::get<T>()} deserialization path. See
     * {@link StdDeserializer} for a library of ready-made deserializers, including
     * {@link StdDeserializer#forClass(Class)} for records and POJOs.
     *
     * @param deserializer the deserializer to apply
     * @return the deserialized object
     * @throws SimdjsonError if the value cannot be deserialized
     */
    public <T> T deserialize(Deserializer<T> deserializer) {
        return deserializer.deserialize(this);
    }

    // ------------------------------------------------------------------
    // Aggregate conveniences
    // ------------------------------------------------------------------

    /**
     * Count the number of elements if this value is an array. Leaves the value rewound.
     */
    public long countElements() {
        OnDemandArray a = getArray();
        long answer = a.countElements();
        iterOrThrow().moveAtStart();
        return answer;
    }

    /**
     * Count the number of key/value pairs if this value is an object. Leaves the value rewound.
     */
    public long countFields() {
        OnDemandObject o = getObject();
        long answer = o.countFields();
        iterOrThrow().moveAtStart();
        return answer;
    }

    // ------------------------------------------------------------------
    // Navigation
    // ------------------------------------------------------------------

    /**
     * Look up a field by name on an object (order-insensitive). Equivalent to
     * {@code getObject().atKey(key)}.
     */
    public OnDemandValue atKey(String key) {
        return getObject().atKey(key);
    }

    /**
     * Get the value at the given index in an array.
     */
    public OnDemandValue at(long index) {
        return getArray().at(index);
    }

    /**
     * Get the value associated with the given RFC 6901 JSON pointer.
     *
     * <p>Port of {@code value::at_pointer}. Key matching does not unescape keys. An empty
     * pointer returns this value. A well-formed pointer on a scalar is {@link ErrorCode#NO_SUCH_FIELD};
     * a malformed pointer is {@link ErrorCode#INVALID_JSON_POINTER}.
     *
     * @param jsonPointer the RFC 6901 JSON pointer
     * @return the pointed-to value
     * @throws SimdjsonError if the value cannot be resolved
     */
    public OnDemandValue atPointer(String jsonPointer) {
        if (jsonPointer.isEmpty()) {
            return this;
        }
        JsonType t = type();
        switch (t) {
            case ARRAY:
                return getArray().atPointer(jsonPointer);
            case OBJECT:
                return getObject().atPointer(jsonPointer);
            default:
                // A non-empty string can be invalid, or accessing a primitive (issue 2154).
                if (JsonPointerUtil.isPointerWellFormed(jsonPointer)) {
                    throw new SimdjsonError(ErrorCode.NO_SUCH_FIELD);
                }
                throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
    }

    /**
     * Get the value associated with the given JSONPath expression.
     *
     * <p>{@code "$"} is the root selector and yields this very value, mirroring the {@code
     * value::at_path} short-circuit ({@code value::at_pointer("")} already returns this
     * value). Objects and arrays reached through this value keep rejecting the selector,
     * matching their {@code at_pointer("")} behaviour pinned by the container-side guard.
     *
     * @param jsonPath the JSONPath expression
     * @return the pointed-to value
     * @throws SimdjsonError if the path is invalid
     */
    public OnDemandValue atPath(String jsonPath) {
        // The root selector addresses the receiver itself (C++ value::at_path).
        if (jsonPath.equals("$")) {
            return this;
        }
        if (jsonPath.isEmpty()) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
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
}