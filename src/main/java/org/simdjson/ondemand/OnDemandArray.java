package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.JsonPathUtil;
import org.simdjson.internal.JsonPointerUtil;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Iterator;

/**
 * A lazy, iterable JSON array from the on-demand API.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::array}
 * ({@code generic/ondemand/array.h}, {@code array-inl.h}). {@link #iterator()} walks the
 * array's elements without building the whole container up front.
 */
public final class OnDemandArray implements Iterable<OnDemandValue> {

    /**
     * Return this array's complete raw JSON source and consume it (including the trailing
     * {@code ]}). Port of the C++ {@code ondemand::array::raw_json()}.
     *
     * @return the raw JSON text, copied independently of the parser's input buffer
     */
    public String rawJson() {
        return iterOrThrow().rawJson(true);
    }

    /**
     * Return the complete raw JSON source of this array and consume it (trimmed).
     *
     * @return the trimmed raw JSON text
     */
    public String toJsonString() {
        return org.simdjson.internal.JsonFormatUtils.trim(rawJson());
    }

    private final ValueIterator iter;

    /**
     * Create a new invalid array.
     */
    public OnDemandArray() {
        this.iter = null;
    }

    OnDemandArray(ValueIterator iter) {
        this.iter = iter;
    }

    private ValueIterator iterOrThrow() {
        if (iter == null) {
            throw new IllegalStateException("OnDemandArray is invalid");
        }
        return iter;
    }

    static OnDemandArray start(ValueIterator iter) {
        iter.startArray();
        return new OnDemandArray(iter);
    }

    /**
     * Start a root array, running the document-root validation
     * ({@link ValueIterator#startRootArray}) that checks the buffer actually ends with
     * {@code ]} and is balanced. Used by {@code OnDemandDocument.getArray()}, mirroring C++
     * {@code array::start_root}.
     */
    static OnDemandArray startRoot(ValueIterator iter) {
        iter.startRootArray();
        return new OnDemandArray(iter);
    }

    /**
     * An iterator over the array's elements.
     */
    @Override
    public Iterator<OnDemandValue> iterator() {
        return new OnDemandArrayIterator(iterOrThrow());
    }

    /**
     * Whether the array is empty. Rewinds the array at its beginning afterwards.
     */
    public boolean isEmpty() {
        ValueIterator v = iterOrThrow();
        return !v.resetArray();
    }

    /**
     * Count the number of elements. Must be called before iteration begins; the array is
     * rewound at its beginning afterwards.
     */
    public long countElements() {
        ValueIterator v = iterOrThrow();
        long count = 0;
        OnDemandArrayIterator it = new OnDemandArrayIterator(v);
        while (it.hasNext()) {
            // next() yields one element (and, on the next hasNext(), advances past it).
            it.next();
            count++;
        }
        ErrorCode e = v.error();
        if (e != null) {
            throw new SimdjsonError(e);
        }
        v.resetArray();
        return count;
    }

    /**
     * Get the value at the given index. Linear time.
     *
     * @param index the element index
     * @return the value
     * @throws SimdjsonError with {@link ErrorCode#INDEX_OUT_OF_BOUNDS} if {@code index} is out of range
     */
    public OnDemandValue at(long index) {
        ValueIterator v = iterOrThrow();
        if (!v.isOpen()) {
            throw new SimdjsonError(ErrorCode.OUT_OF_ORDER_ITERATION);
        }
        long i = 0;
        OnDemandArrayIterator it = new OnDemandArrayIterator(v);
        while (it.hasNext()) {
            OnDemandValue cur = it.next();
            if (i == index) {
                return cur;
            }
            i++;
        }
        throw new SimdjsonError(ErrorCode.INDEX_OUT_OF_BOUNDS);
    }

    /**
     * Look up the value at the given RFC 6901 JSON pointer.
     *
     * <p>An empty pointer is rejected here: only documents and values resolve it to themselves
     * (RFC 6901), mirroring {@code array::at_pointer}'s guard against reading past an empty
     * pointer.
     *
     * @param jsonPointer the JSON pointer (must start with {@code /})
     * @return the pointed-to value
     * @throws SimdjsonError with {@link ErrorCode#INDEX_OUT_OF_BOUNDS},
     *         {@link ErrorCode#INVALID_JSON_POINTER}, {@link ErrorCode#INCORRECT_TYPE}, ...
     */
    public OnDemandValue atPointer(String jsonPointer) {
        // An empty pointer has no first character: reading it used to walk straight into the
        // token stream (the null-deref analogue upstream guards against with
        // `json_pointer.empty() ||`).
        if (jsonPointer.isEmpty() || jsonPointer.charAt(0) != '/') {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        jsonPointer = jsonPointer.substring(1);
        // '-' means "the append position"; not supported because we return a real element.
        if (jsonPointer.equals("-")) {
            throw new SimdjsonError(ErrorCode.INDEX_OUT_OF_BOUNDS);
        }

        JsonPointerUtil.ArrayIndex parsed = JsonPointerUtil.parseArrayPrefix(jsonPointer);
        long arrayIndex = parsed.index();
        int consumed = parsed.consumedBytes();

        OnDemandValue child = at(arrayIndex);
        if (consumed < jsonPointer.length()) {
            child = child.atPointer(jsonPointer.substring(consumed));
        }
        return child;
    }

    /**
     * Look up the value at the given JSONPath expression (trivially convertible to a JSON
     * pointer), e.g. {@code $[0][1]}.
     *
     * @param jsonPath the JSONPath expression
     * @return the pointed-to value
     * @throws SimdjsonError if the path is invalid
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
            return "OnDemandArray[invalid]";
        }
        // Non-consuming, non-throwing: this is a lazy iterator, so iterating to print the
        // contents would consume (and could invalidate) the document. Just show the raw
        // opening token for debugging.
        return "OnDemandArray" + rawContainerToken();
    }

    /**
     * The raw text of this array's opening token (e.g. {@code "[0, 1"} truncated), without
     * consuming the iterator.
     */
    private String rawContainerToken() {
        try {
            long start = iter.peekStart();
            long len = Math.min(iter.peekStartLength(), 32);
            byte[] bytes = new byte[(int) len];
            MemorySegment.copy(iter.jsonIter().buf(), ValueLayout.JAVA_BYTE, start, bytes, 0, (int) len);
            String s = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).trim();
            if (iter.peekStartLength() > 32) {
                s += "...";
            }
            return s;
        } catch (RuntimeException e) {
            return "[?]";
        }
    }
}