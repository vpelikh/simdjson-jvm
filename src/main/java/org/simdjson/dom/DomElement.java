package org.simdjson.dom;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.TapeRef;
import org.simdjson.internal.TapeType;
import org.simdjson.internal.JsonPathUtil;
import org.simdjson.internal.JsonPointerUtil;

import java.util.List;
import java.util.Objects;

/**
 * A JSON element: a value in a JSON document.
 *
 * <p>Represents a JSON null, boolean, string, number, array or object. It is a thin,
 * type-safe wrapper around a {@link TapeRef} pointing at a single tape entry, with no
 * parsing logic. 1:1 port of the C++ {@code simdjson::dom::element} ({@code dom/element.h},
 * {@code element-inl.h}).
 *
 * <p>Retrieve a value with one of the {@code get*} methods, check its kind with one of the
 * {@code is*} methods, iterate a container with {@link #getArray()}/{@link #getObject()}, or
 * navigate with {@link #atKey(String)}, {@link #at(long)} or {@link #atPointer(String)}.
 * Each typed access returns the value and throws a {@link SimdjsonError} carrying the
 * {@link ErrorCode} (most often {@link ErrorCode#INCORRECT_TYPE} when the types don't match).
 */
public final class DomElement implements Comparable<DomElement> {

    private final TapeRef tape;

    /**
     * The underlying tape reference to this element's entry.
     *
     * @return the backing tape reference (for internal/iteration use)
     */
    TapeRef tape() {
        return tape;
    }

    /**
     * Create a new, invalid element (no backing tape reference).
     */
    public DomElement() {
        this.tape = null;
    }

    DomElement(TapeRef tape) {
        this.tape = Objects.requireNonNull(tape, "tape");
    }

    /** @return the tape index of this element (used for ordering/equality). */
    long index() {
        return tape.jsonIndex();
    }

    /**
     * Whether this element references the same JSON item as {@code other}.
     *
     * <p>Mirrors C++ {@code element::operator==}, which compares the two elements' tape
     * positions ({@code tape.json_index}). Two {@code DomElement} instances that point at
     * the same tape entry of the same document compare equal. A {@code null}-backed
     * (uninitialized) element is equal only to another uninitialized element.
     *
     * @param other the object to compare against
     * @return {@code true} if both reference the same JSON item
     */
    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof DomElement)) {
            return false;
        }
        DomElement that = (DomElement) other;
        if (tape == null || that.tape == null) {
            return tape == that.tape;
        }
        return tape.jsonIndex() == that.tape.jsonIndex();
    }

    /**
     * The hash code of this element, consistent with {@link #equals(Object)}: derived from
     * its tape position.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return tape == null ? 0 : (int) tape.jsonIndex();
    }

    /**
     * Compare this element to {@code other} by tape position, providing a total order over
     * the elements of a document.
     *
     * <p>Mirrors C++ {@code element::operator<}, which compares {@code tape.json_index} and
     * allows elements to be used in ordered C++ STL containers.
     *
     * @param other the element to compare against
     * @return a negative, zero or positive value as this precedes, equals or follows
     *         {@code other}
     */
    @Override
    public int compareTo(DomElement other) {
        if (tape == null || other.tape == null) {
            if (tape == null && other.tape == null) {
                return 0;
            }
            return tape == null ? -1 : 1;
        }
        return Long.compare(tape.jsonIndex(), other.tape.jsonIndex());
    }

    /**
     * The concrete JSON type of this element.
     *
     * @return the {@link ElementType}
     */
    public ElementType type() {
        return elementTypeAt(tape);
    }

    /**
     * The {@link ElementType} of the tape entry {@code ref} points at: the same mapping
     * {@link #type()} performs, exposed so tape-level callers can dispatch without materialising an
     * element view. Single source of truth for both the view API and {@link DomCursor}.
     *
     * @param ref a tape reference to an element
     * @return the element's {@link ElementType}
     */
    static ElementType elementTypeAt(TapeRef ref) {
        return elementTypeAt(ref.tapeRefType());
    }

    /**
     * The {@link ElementType} a tape tag maps to — the one mapping behind {@link #type()}, exposed so
     * a caller holding only a tape segment and a slot (see {@link DomCursor#type()}) can dispatch
     * without allocating a reference for the node it is standing on.
     *
     * @param tapeType the tag of a tape entry
     * @return the element's {@link ElementType}
     */
    static ElementType elementTypeAt(TapeType tapeType) {
        if (tapeType == TapeType.FALSE_VALUE) {
            return ElementType.BOOL;             // booleans share a tag pair; TRUE maps through the switch
        }
        return tapeTypeToElementType(tapeType);
    }

    private static ElementType tapeTypeToElementType(TapeType t) {
        switch (t) {
            case START_ARRAY:
                return ElementType.ARRAY;
            case START_OBJECT:
                return ElementType.OBJECT;
            case INT64:
                return ElementType.INT64;
            case UINT64:
                return ElementType.UINT64;
            case DOUBLE:
                return ElementType.DOUBLE;
            case STRING:
                return ElementType.STRING;
            case TRUE_VALUE:
                return ElementType.BOOL;
            case FALSE_VALUE:
                return ElementType.BOOL;
            case NULL_VALUE:
                return ElementType.NULL_VALUE;
            case BIGINT:
                return ElementType.BIGINT;
            default:
                throw new IllegalStateException("Unexpected tape type: " + t);
        }
    }

    /**
     * Cast this element to an array.
     *
     * @return a {@link DomArray} to iterate
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not an array
     */
    public DomArray getArray() {
        if (tapeRefType() == TapeType.START_ARRAY) {
            return new DomArray(tape);
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * Cast this element to an object.
     *
     * @return a {@link DomObject} to look up or iterate
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not an object
     */
    public DomObject getObject() {
        if (tapeRefType() == TapeType.START_OBJECT) {
            return new DomObject(tape);
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * Cast this element to a string.
     *
     * <p>The returned string is guaranteed to be valid UTF-8 and is unescaped. It is stored
     * in the document and is invalidated when the parser parses again or is destroyed.
     *
     * @return the string value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not a string
     */
    public String getString() {
        if (tapeRefType() == TapeType.STRING) {
            return tape.getString();
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * The length in bytes of the string referenced by this element.
     *
     * @return the string length in bytes
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not a string
     */
    public int getStringLength() {
        if (tapeRefType() == TapeType.STRING) {
            return tape.getStringLength();
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * Cast this element to a signed 64-bit integer.
     *
     * @return the integer value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not
     *         an integer, or {@link ErrorCode#NUMBER_OUT_OF_RANGE} if its value is too large
     *         (or is an unsigned integer above {@code Long.MAX_VALUE})
     */
    public long getInt64() {
        if (tapeRefType() == TapeType.INT64) {
            return tape.nextLong();
        }
        if (tapeRefType() == TapeType.UINT64) {
            long result = tape.nextLong(); // raw bits of the unsigned value
            if (result < 0) {
                throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
            }
            return result;
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * Cast this element to an unsigned 64-bit integer, returned as a {@code long} holding
     * the raw 64-bit pattern.
     *
     * @return the unsigned value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not
     *         an integer, or {@link ErrorCode#NUMBER_OUT_OF_RANGE} if it is negative
     */
    public long getUint64() {
        if (tapeRefType() == TapeType.UINT64) {
            return tape.nextLong();
        }
        if (tapeRefType() == TapeType.INT64) {
            long v = tape.nextLong();
            if (v < 0) {
                throw new SimdjsonError(ErrorCode.NUMBER_OUT_OF_RANGE);
            }
            return v;
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * Cast this element to a double.
     *
     * @return the double value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not a number
     */
    public double getDouble() {
        if (tapeRefType() == TapeType.DOUBLE) {
            return tape.nextDouble();
        }
        if (tapeRefType() == TapeType.UINT64) {
            return asUnsignedDouble(tape.nextLong());
        }
        if (tapeRefType() == TapeType.INT64) {
            return (double) tape.nextLong();
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * Cast this element to a boolean.
     *
     * @return the boolean value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not a boolean
     */
    public boolean getBool() {
        if (tapeRefType() == TapeType.TRUE_VALUE) {
            return true;
        }
        if (tapeRefType() == TapeType.FALSE_VALUE) {
            return false;
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * Read this element as a big integer (a raw digit string).
     *
     * @return the raw digit string
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if this element is not a big integer
     */
    public String getBigint() {
        if (tapeRefType() == TapeType.BIGINT) {
            return tape.getString();
        }
        throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
    }

    /**
     * Whether this element is a JSON array.
     */
    public boolean isArray() {
        return tapeRefType() == TapeType.START_ARRAY;
    }

    /**
     * Whether this element is a JSON object.
     */
    public boolean isObject() {
        return tapeRefType() == TapeType.START_OBJECT;
    }

    /**
     * Whether this element is a JSON string.
     */
    public boolean isString() {
        return tapeRefType() == TapeType.STRING;
    }

    /**
     * Whether this element is a JSON number that fits in a signed 64-bit integer.
     *
     * <p>Mirrors C++ {@code element::is_int64()} ({@code is<int64_t>()}), which is true when
     * {@code get_int64()} succeeds: an {@code INT64}, or a {@code UINT64} whose value is at or
     * below {@code Long.MAX_VALUE}.
     */
    public boolean isInt64() {
        try {
            getInt64();
            return true;
        } catch (SimdjsonError e) {
            return false;
        }
    }

    /**
     * Whether this element is a JSON number that fits in an unsigned 64-bit integer.
     *
     * <p>Mirrors C++ {@code element::is_uint64()} ({@code is<uint64_t>()}), which is true when
     * {@code get_uint64()} succeeds: a {@code UINT64}, or a non-negative {@code INT64}.
     */
    public boolean isUint64() {
        try {
            getUint64();
            return true;
        } catch (SimdjsonError e) {
            return false;
        }
    }

    /**
     * Whether this element is a JSON number that fits in a double.
     *
     * <p>Mirrors C++ {@code element::is_double()} ({@code is<double>()}), which is true when
     * {@code get_double()} succeeds: a {@code DOUBLE}, {@code UINT64} or {@code INT64}.
     */
    public boolean isDouble() {
        try {
            getDouble();
            return true;
        } catch (SimdjsonError e) {
            return false;
        }
    }

    /**
     * Whether this element is a JSON number (integer or floating point).
     *
     * <p>Mirrors C++ {@code element::is_number()} ({@code is_int64() || is_uint64() || is_double()}).
     */
    public boolean isNumber() {
        TapeType t = tapeRefType();
        return t == TapeType.INT64 || t == TapeType.UINT64 || t == TapeType.DOUBLE;
    }

    /**
     * Whether this element is a JSON {@code true} or {@code false}.
     */
    public boolean isBool() {
        TapeType t = tapeRefType();
        return t == TapeType.TRUE_VALUE || t == TapeType.FALSE_VALUE;
    }

    /**
     * Whether this element is a JSON {@code null}.
     */
    public boolean isNull() {
        return tapeRefType() == TapeType.NULL_VALUE;
    }

    /**
     * Whether this element is a big integer (a number exceeding the 64-bit range).
     */
    public boolean isBigint() {
        return tapeRefType() == TapeType.BIGINT;
    }

    private TapeType tapeRefType() {
        return tape == null ? null : tape.tapeRefType();
    }

    /**
     * Interpret a {@code long} as an unsigned 64-bit value and widen it to double, correctly
     * rounded to nearest-even, matching C++ {@code double(uint64_t)}.
     *
     * <p>A naive {@code (double)(value & 0x7FFF...L) + (double)(1L << 63)} is wrong twice over:
     * {@code 1L << 63} is {@link Long#MIN_VALUE} (negative), and it also loses the round-up
     * carry into the low bits. For an unsigned value {@code u >= 2^63} every representable
     * double is a multiple of {@code 2^11}, so {@code u = q*2^11 + r}: rounding {@code q} by
     * the dropped remainder {@code r} (with round-half-to-even) and scaling by {@code 2^11}
     * gives the exact result. {@code value >>> 11} is a positive {@code long} that is exactly
     * representable as a double, so {@code q}, {@code q+1} and the final scaling are all exact.
     */
    private static double asUnsignedDouble(long value) {
        if (value >= 0) {
            return (double) value;
        }
        long q = value >>> 11;
        long r = value & 0x7FFL;
        if (r > 1024L || (r == 1024L && (q & 1L) == 1L)) {
            q++;
        }
        return (double) q * 2048.0;
    }

    /**
     * Get the value associated with the given key, if this element is an object.
     *
     * <p>The key is matched against the <strong>unescaped</strong> JSON.
     *
     * @param key the unescaped field key
     * @return the field value, or {@link ErrorCode#NO_SUCH_FIELD} if the field does not
     *         exist, or {@link ErrorCode#INCORRECT_TYPE} if this is not an object
     */
    public DomElement atKey(String key) {
        return getObject().atKey(key);
    }

    /**
     * Get the value associated with the given key in a case-insensitive manner, if this
     * element is an object.
     *
     * <p>Mirrors C++ {@code element::at_key_case_insensitive}. Key comparison is ASCII-only
     * (<em>not</em> Unicode-aware); see {@link DomObject#atKeyCaseInsensitive(String)}. Both
     * the keys in the object and {@code key} are matched against <strong>unescaped</strong>
     * JSON.
     *
     * @param key the unescaped key to look up
     * @return the field value, or {@link ErrorCode#NO_SUCH_FIELD} if the field does not
     *         exist, or {@link ErrorCode#INCORRECT_TYPE} if this is not an object
     */
    public DomElement atKeyCaseInsensitive(String key) {
        return getObject().atKeyCaseInsensitive(key);
    }

    /**
     * Get the value at the given index, if this element is an array.
     *
     * @param index the element index
     * @return the value at the index
     * @throws SimdjsonError with {@link ErrorCode#INDEX_OUT_OF_BOUNDS} if the index is out of range
     */
    public DomElement at(long index) {
        return getArray().at(index);
    }

    /**
     * Get the value associated with the given JSON pointer (RFC 6901).
     *
     * <p>The empty pointer returns this element itself.
     *
     * @param jsonPointer the RFC 6901 JSON pointer
     * @return the pointed-to element
     * @throws SimdjsonError with {@link ErrorCode#NO_SUCH_FIELD},
     *         {@link ErrorCode#INDEX_OUT_OF_BOUNDS}, {@link ErrorCode#INCORRECT_TYPE},
     *         {@link ErrorCode#INVALID_JSON_POINTER}
     */
    public DomElement atPointer(String jsonPointer) {
        Objects.requireNonNull(jsonPointer, "jsonPointer");
        switch (tapeRefType()) {
            case START_OBJECT:
                return objectAtPointer(jsonPointer);
            case START_ARRAY:
                return arrayAtPointer(jsonPointer);
            default: {
                if (!jsonPointer.isEmpty()) {
                    // A non-empty pointer on a primitive: NO_SUCH_FIELD if well-formed,
                    // INVALID_JSON_POINTER if malformed (mirrors element::at_pointer).
                    if (JsonPointerUtil.isPointerWellFormed(jsonPointer)) {
                        throw new SimdjsonError(ErrorCode.NO_SUCH_FIELD);
                    }
                    throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
                }
                return new DomElement(tape);
            }
        }
    }

    private DomElement objectAtPointer(String p) {
        return new DomObject(tape).atPointer(p);
    }

    private DomElement arrayAtPointer(String p) {
        return new DomArray(tape).atPointer(p);
    }

    /**
     * Get the value associated with the given JSONPath, treating this element as the root of
     * its own document.
     *
     * <p>Port of {@code element::at_path}. The JSONPath is first converted to a JSON pointer
     * and then resolved via {@link #atPointer(String)}.
     *
     * @param jsonPath the JSONPath expression (may start with {@code $})
     * @return the pointed-to element
     * @throws SimdjsonError with {@link ErrorCode#INVALID_JSON_POINTER} if the path is
     *         malformed, or the error from {@link #atPointer(String)}
     */
    public DomElement atPath(String jsonPath) {
        Objects.requireNonNull(jsonPath, "jsonPath");
        String pointer = JsonPathUtil.toPointer(jsonPath);
        if (pointer == null) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        return atPointer(pointer);
    }

    /**
     * Get every value matching the given JSONPath, which may contain {@code *} wildcards.
     *
     * <p>Port of {@code element::at_path_with_wildcard}: on an array or object this returns
     * all matches of the wildcard path; on a primitive it returns an empty list, except for
     * the lone root selector {@code $}, which names the element itself whatever its type
     * (mirrors the {@code json_path == "$"} short-circuit of {@code element::at_path_with_
     * wildcard}, ahead of parsing and of the container-type dispatch).
     *
     * @param jsonPath the JSONPath expression (may start with {@code $})
     * @return the matching elements (possibly empty)
     * @throws SimdjsonError with {@link ErrorCode#INVALID_JSON_POINTER} if the path is malformed
     */
    public List<DomElement> atPathWithWildcard(String jsonPath) {
        Objects.requireNonNull(jsonPath, "jsonPath");
        if ("$".equals(jsonPath)) {
            return List.of(this); // the root selector names this node, scalar included
        }
        switch (tapeRefType()) {
            case START_OBJECT:
                return new DomObject(tape).atPathWithWildcard(jsonPath);
            case START_ARRAY:
                return new DomArray(tape).atPathWithWildcard(jsonPath);
            default:
                return List.of();
        }
    }

    /**
     * The {@link Document} owning the tape this element references.
     *
     * @return the backing document
     */
    public Document document() {
        return tape == null ? null : tape.doc();
    }

    /**
     * A {@link DomCursor} positioned on this element, for traversals that should not materialise a
     * view per visited node.
     *
     * <p>C++ equivalent: taking {@code element} by value and iterating it — here, one mutable position
     * per traversal instead of an object graph per element. The returned cursor borrows this
     * parser's buffers, so (like every view here) it is invalidated by the next parse; allocate one
     * per traversal, or reuse a single instance through {@link DomCursor#reset(DomElement)}.
     *
     * @return a cursor sitting on this element
     * @see DomCursor
     */
    public DomCursor cursor() {
        return new DomCursor(this);
    }

    /**
     * Serialize this element to a compact (minified) JSON string.
     *
     * <p>Port of the C++ {@code simdjson::internal::string_builder<mini_formatter>}
     * ({@code dom/serialization-inl.h}): the DOM tape entries are re-serialized back to their
     * JSON text form, walking the tape iteratively with an explicit depth stack (the
     * {@code is_object[]} stack and {@code MAX_DEPTH = 16} recursion guard). The result is valid
     * JSON that, when re-parsed, yields an equivalent DOM.
     *
     * @return the JSON text of this element
     * @throws SimdjsonError if this element is invalid (has no backing tape)
     */
    public String toJsonString() {
        if (tape == null) {
            throw new SimdjsonError(ErrorCode.UNEXPECTED_ERROR);
        }
        return DomSerializer.toJsonString(this);
    }

    /**
     * Alias for {@link #toJsonString()} matching the C++ {@code minify} free function name.
     *
     * @return the compact JSON text of this element
     */
    public String minify() {
        return toJsonString();
    }

    /**
     * Pretty-print this element with indentation.
     *
     * <p>Port of the C++ free function {@code simdjson::prettify(element)}, which uses
     * {@code internal::string_builder<pretty_formatter>} (newline after each value and four
     * spaces per nesting level).
     *
     * @return the indented JSON text
     * @throws SimdjsonError if this element is invalid (has no backing tape)
     */
    public String prettify() {
        if (tape == null) {
            throw new SimdjsonError(ErrorCode.UNEXPECTED_ERROR);
        }
        return DomSerializer.prettify(this);
    }
}
