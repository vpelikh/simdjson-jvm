package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.JsonPathUtil;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Objects;

/**
 * A lazy JSON object from the on-demand API.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::object}
 * ({@code generic/ondemand/object.h}, {@code object-inl.h}). {@link #iterator()} walks the
 * object's fields, or you can look fields up by key with {@link #atKey}.
 */
public final class OnDemandObject implements Iterable<OnDemandField> {

    /**
     * Return this object's complete raw JSON source and consume it (including the trailing
     * {@code }}). Port of the C++ {@code ondemand::object::raw_json()}.
     *
     * @return the raw JSON text, copied independently of the parser's input buffer
     */
    public String rawJson() {
        return iterOrThrow().rawJson(true);
    }

    /**
     * Return the complete raw JSON source of this object and consume it (trimmed).
     *
     * @return the trimmed raw JSON text
     */
    public String toJsonString() {
        return org.simdjson.internal.JsonFormatUtils.trim(rawJson());
    }

    private final ValueIterator iter;

    /**
     * A snapshot of an on-demand object's scanning position, returned by
     * {@link #getCurrentPosition()}. Port of the C++ {@code object_position}: it holds the token
     * position and depth so that a missed optional field can be recovered with
     * {@link #revertPosition(ObjectPosition)} instead of a full {@link #countFields() reset}.
     */
    public record ObjectPosition(int position, int depth) {}

    /**
     * Create a new invalid object.
     */
    public OnDemandObject() {
        this.iter = null;
    }

    OnDemandObject(ValueIterator iter) {
        this.iter = iter;
    }

    private ValueIterator iterOrThrow() {
        if (iter == null) {
            throw new IllegalStateException("OnDemandObject is invalid");
        }
        return iter;
    }

    static OnDemandObject start(ValueIterator v) {
        v.startObject();
        return new OnDemandObject(v);
    }

    /**
     * Start a root object, running the document-root validation
     * ({@link ValueIterator#checkRootObject} via {@link ValueIterator#startRootObject}) that
     * checks the buffer actually ends with {@code }} and is balanced. Used by
     * {@code OnDemandDocument.getObject()}, mirroring C++ {@code object::start_root}.
     */
    static OnDemandObject startRoot(ValueIterator v) {
        v.startRootObject();
        return new OnDemandObject(v);
    }

    /** Resume an already-started object value. */
    static OnDemandObject resume(ValueIterator v) {
        return new OnDemandObject(v);
    }

    /**
     * An iterator over the object's fields.
     */
    @Override
    public Iterator<OnDemandField> iterator() {
        return new OnDemandObjectIterator(iterOrThrow());
    }

    /**
     * Whether the object is empty. Rewinds the object at its beginning afterwards.
     */
    public boolean isEmpty() {
        ValueIterator v = iterOrThrow();
        return !v.resetObject();
    }

    /**
     * Count the number of key/value pairs. Must be called before iteration begins; the object
     * is rewound at its beginning afterwards.
     */
    public long countFields() {
        ValueIterator v = iterOrThrow();
        long count = 0;
        OnDemandObjectIterator it = new OnDemandObjectIterator(v);
        while (it.hasNext()) {
            // next() dereferences (consuming the key) then advances, mirroring the C++ range-for.
            it.next();
            count++;
        }
        ErrorCode e = v.error();
        if (e != null) {
            throw new SimdjsonError(e);
        }
        v.resetObject();
        return count;
    }

    /**
     * Capture the object's current scanning position, so a later missed optional field can be
     * recovered with {@link #revertPosition(ObjectPosition)} without a full rescan from the start.
     *
     * <p>Port of {@code object::get_current_position()}: the fields consumed so far stay valid, so
     * reverting is ~20-28% faster than {@code reset()} on a miss, close to
     * {@code findFieldUnordered}.
     *
     * @return an opaque snapshot of the current position
     */
    public ObjectPosition getCurrentPosition() {
        ValueIterator v = iterOrThrow();
        return new ObjectPosition(v.position(), v.liveDepth());
    }

    /**
     * Restore a position captured by {@link #getCurrentPosition()}, skipping the rescan that
     * {@link #countFields() reset} would perform.
     *
     * <p>Port of {@code object::revert_position}. Unlike ordinary re-entry it does not require the
     * live depth to be one level shallower than the snapshot: depending on what was captured and
     * what has happened since, the live depth can be any number of levels away.
     *
     * @param position a snapshot previously returned by {@link #getCurrentPosition()}
     */
    public void revertPosition(ObjectPosition position) {
        Objects.requireNonNull(position, "position");
        iterOrThrow().reenterAt(position.position(), position.depth());
    }

    /**
     * Walk this object once, invoking {@code consumer} for every field whose key is in
     * {@code selector}, with the field's selector index and value. This is the Java analogue of
     * the C++ {@code object::for_each<KeySelector>} used by the reflected deserializer, and lets
     * you fill several components from a single pass over an object.
     *
     * <p>Only one field is dispatched per matched key (the selector keys are distinct, and an
     * object cannot legally repeat a key). Fields whose key is not in the selector are skipped.
     * If the consumer returns a non-{@link ErrorCode#SUCCESS} code, the walk stops and that code is
     * returned. If iteration itself fails (e.g. malformed JSON), that error is returned instead.
     *
     * @param selector the keys to match, in the order their indices are reported
     * @param consumer the per-matched-field callback
     * @return {@link ErrorCode#SUCCESS} if the whole object was consumed cleanly
     */
    public ErrorCode forEach(KeySelector selector, FieldConsumer consumer) {
        ValueIterator v = iterOrThrow();
        OnDemandObjectIterator it = new OnDemandObjectIterator(v);
        while (it.hasNext()) {
            OnDemandField field = it.next();
            int matchedIndex = selector.matchRawKey(field.key());
            if (matchedIndex == KeySelector.KEY_ESCAPED) {
                // Escaped key: fall back to unescaping, which allocates a String (rare path).
                String key;
                try {
                    key = field.unescapedKey();
                } catch (SimdjsonError ex) {
                    return ex.error();
                }
                matchedIndex = selector.matchIndex(key).orElse(-1);
            }
            if (matchedIndex < 0) {
                continue;
            }
            ErrorCode e = consumer.onField(matchedIndex, field.value());
            if (e != ErrorCode.SUCCESS) {
                return e;
            }
        }
        ErrorCode e = v.error();
        return e != null ? e : ErrorCode.SUCCESS;
    }

    /**
     * Walk every field of this object, invoking {@code visitor} for each. Unlike
     * {@link #forEach(KeySelector, FieldConsumer)}, unknown keys are not skipped: the visitor sees
     * them and can report {@link ErrorCode#UNKNOWN_FIELD}. Iteration errors are likewise returned.
     *
     * <p>This is the Java analogue of the C++ reflected deserializer's whole-object walk used when
     * flattened members or strict unknown-field checking require visiting every key (issue #6).
     *
     * @param visitor the per-field callback
     * @return {@link ErrorCode#SUCCESS} if the whole object was consumed cleanly
     */
    public ErrorCode forEachField(java.util.function.Function<OnDemandField, ErrorCode> visitor) {
        ValueIterator v = iterOrThrow();
        OnDemandObjectIterator it = new OnDemandObjectIterator(v);
        while (it.hasNext()) {
            OnDemandField field = it.next();
            ErrorCode e = visitor.apply(field);
            if (e != ErrorCode.SUCCESS) {
                return e;
            }
        }
        ErrorCode e = v.error();
        return e != null ? e : ErrorCode.SUCCESS;
    }

    /**
     * Deserialize this object into a Java record or POJO using {@link StdDeserializer#forClass(Class)}.
     *
     * <p>Convenience wrapper around {@link OnDemandValue#deserialize(Deserializer)} applied to this
     * object treated as a value.
     *
     * @param type the record or POJO class to deserialize into
     * @return the deserialized instance
     * @throws SimdjsonError if the object cannot be deserialized
     */
    public <T> T deserialize(Class<T> type) {
        return new OnDemandValue(iterOrThrow()).deserialize(StdDeserializer.forClass(type));
    }

    /**
     * Look up a field by name in the order fields appear. Fields must be accessed in order.
     *
     * @param key the (unescaped) key to look up
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#NO_SUCH_FIELD} if the key is absent
     */
    public OnDemandValue findField(String key) {
        if (!iterOrThrow().findFieldRaw(toUtf8(key))) {
            throw new SimdjsonError(ErrorCode.NO_SUCH_FIELD);
        }
        return new OnDemandValue(iterOrThrow().child());
    }

    /**
     * Look up a field by name without regard to key order.
     *
     * @param key the (unescaped) key to look up
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#NO_SUCH_FIELD} if the key is absent
     */
    public OnDemandValue findFieldUnordered(String key) {
        if (!iterOrThrow().findFieldUnorderedRaw(toUtf8(key))) {
            throw new SimdjsonError(ErrorCode.NO_SUCH_FIELD);
        }
        return new OnDemandValue(iterOrThrow().child());
    }

    /**
     * Look up a field by name without regard to key order (equivalent to
     * {@code findFieldUnordered}).
     */
    public OnDemandValue atKey(String key) {
        return findFieldUnordered(key);
    }

    private static byte[] toUtf8(String key) {
        return key.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Look up the value at the given RFC 6901 JSON pointer. Key matching is order-sensitive
     * (like {@link #findField}) and compares the raw (unescaped, byte-for-byte) key. The {@code ~0}
     * and {@code ~1} escape sequences are resolved.
     *
     * <p>An empty pointer is rejected here: only documents and values resolve it to themselves
     * (RFC 6901), mirroring {@code object::at_pointer}'s guard against reading past an empty
     * pointer.
     *
     * @param jsonPointer the JSON pointer (must start with {@code /})
     * @return the pointed-to value
     * @throws SimdjsonError with {@link ErrorCode#NO_SUCH_FIELD},
     *         {@link ErrorCode#INVALID_JSON_POINTER}, ...
     */
    public OnDemandValue atPointer(String jsonPointer) {
        // An empty pointer has no first character: reading it used to walk straight into the
        // token stream (the null-deref analogue upstream guards against with
        // `json_pointer.empty() ||`).
        if (jsonPointer.isEmpty() || jsonPointer.charAt(0) != '/') {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        jsonPointer = jsonPointer.substring(1);
        int slash = jsonPointer.indexOf('/');
        String key = slash < 0 ? jsonPointer : jsonPointer.substring(0, slash);

        OnDemandValue child;
        int escape = key.indexOf('~');
        if (escape >= 0) {
            StringBuilder unescaped = new StringBuilder(key.length());
            for (int i = 0; i < key.length(); i++) {
                char c = key.charAt(i);
                if (c == '~') {
                    if (i + 1 >= key.length()) {
                        throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
                    }
                    char next = key.charAt(++i);
                    if (next == '0') {
                        unescaped.append('~');
                    } else if (next == '1') {
                        unescaped.append('/');
                    } else {
                        throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
                    }
                } else {
                    unescaped.append(c);
                }
            }
            child = findField(unescaped.toString());
        } else {
            child = findField(key);
        }

        if (slash >= 0) {
            child = child.atPointer(jsonPointer.substring(slash));
        }
        return child;
    }

    /**
     * Look up the value at the given JSONPath expression (trivially convertible to a JSON
     * pointer), e.g. {@code $.a.b[0]}.
     *
     * @param jsonPath the JSONPath expression
     * @return the pointed-to value
     * @throws SimdjsonError with {@link ErrorCode#INVALID_JSON_POINTER},
     *         {@link ErrorCode#NO_SUCH_FIELD}, ...
     */
    public OnDemandValue atPath(String jsonPath) {
        if (jsonPath.isEmpty()) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        String pointer = JsonPathUtil.toPointer(jsonPath);
        if (pointer == null) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        return atPointer(pointer);
    }

    @Override
    public String toString() {
        if (iter == null) {
            return "OnDemandObject[invalid]";
        }
        // Non-consuming, non-throwing: this is a lazy iterator, so iterating to print the
        // contents would consume (and could invalidate) the document. Just show the raw
        // opening token for debugging.
        return "OnDemandObject" + rawContainerToken();
    }

    /**
     * The raw text of this object's opening token, without consuming the iterator.
     */
    private String rawContainerToken() {
        try {
            long start = iter.peekStart();
            long len = Math.min(iter.peekStartLength(), 32);
            byte[] bytes = new byte[(int) len];
            java.lang.foreign.MemorySegment.copy(iter.jsonIter().buf(), java.lang.foreign.ValueLayout.JAVA_BYTE,
                    start, bytes, 0, (int) len);
            String s = new String(bytes, StandardCharsets.UTF_8).trim();
            if (iter.peekStartLength() > 32) {
                s += "...";
            }
            return s;
        } catch (RuntimeException e) {
            return "[?]";
        }
    }
}