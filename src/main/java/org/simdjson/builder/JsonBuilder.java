package org.simdjson.builder;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * A programmatic JSON builder that constructs JSON output from sequential calls,
 * useful for writing JSON without manual string concatenation.
 *
 * <p>Port of the JSON Builder API described in simdjson's
 * {@code generic/builder/json_builder.h} (issue #12). This is a stateful,
 * nesting-aware builder: you open a container with {@link #beginObject()} /
 * {@link #beginArray()}, add fields/values, and close with
 * {@link #endObject()} / {@link #endArray()}.
 *
 * <p>Values are added through the {@code addField} / {@code addValue} family of
 * methods. String values are escaped and quoted automatically.
 *
 * <p>Every mutating method returns {@code this} so calls can be chained. The
 * {@link #toString()} returns the completed JSON, auto-closing any containers that
 * are still open.
 */
public final class JsonBuilder {

    /** Nesting context: the container kind and whether it already holds a member. */
    private static final class Context {
        final char kind; // '{' or '['
        boolean hasItems;

        Context(char kind) {
            this.kind = kind;
        }
    }

    private final JsonStringBuilder internals;
    /** The open containers; the bottom sentinel is ROOT. */
    private final Deque<Context> stack = new ArrayDeque<>();
    /** True when the last op in an object wrote a key and is awaiting its value. */
    private boolean pendingObjectValue;
    private boolean closed;

    /**
     * Create a new JSON builder backed by a fresh {@link JsonStringBuilder}.
     */
    public JsonBuilder() {
        this(new JsonStringBuilder());
    }

    /**
     * Create a new JSON builder writing into the given (empty) {@link JsonStringBuilder}.
     */
    public JsonBuilder(JsonStringBuilder builder) {
        this.internals = builder;
        this.stack.push(new Context('\0')); // ROOT sentinel
    }

    // ------------------------------------------------------------------
    // Containers
    // ------------------------------------------------------------------

    /** Start a JSON object at the current position (root, array item or object value). */
    public JsonBuilder beginObject() {
        return beginContainer('{');
    }

    /** Start a JSON array at the current position (root, array item or object value). */
    public JsonBuilder beginArray() {
        return beginContainer('[');
    }

    /** Close the most recent unmatched {@link #beginObject()}. */
    public JsonBuilder endObject() {
        return endContainer('{');
    }

    /** Close the most recent unmatched {@link #beginArray()}. */
    public JsonBuilder endArray() {
        return endContainer('[');
    }

    /** Add a field with a string value to the current object. */
    public JsonBuilder addField(String key, CharSequence value) {
        addKey(key);
        internals.escapeAndAppendWithQuotes(value);
        afterValue();
        return this;
    }

    /** Add a field with a raw (already-valid-JSON, verbatim) value to the current object. */
    public JsonBuilder addFieldRaw(String key, CharSequence rawJson) {
        addKey(key);
        internals.appendRaw(rawJson);
        afterValue();
        return this;
    }

    /** Add a field with a {@code long} value. */
    public JsonBuilder addField(String key, long value) {
        addKey(key);
        internals.append(value);
        afterValue();
        return this;
    }

    /** Add a field with a {@code double} value. */
    public JsonBuilder addField(String key, double value) {
        addKey(key);
        internals.append(value);
        afterValue();
        return this;
    }

    /** Add a field with a {@code boolean} value. */
    public JsonBuilder addField(String key, boolean value) {
        addKey(key);
        internals.append(value);
        afterValue();
        return this;
    }

    /** Add a field whose value is {@code null}. */
    public JsonBuilder addFieldNull(String key) {
        addKey(key);
        internals.appendNull();
        afterValue();
        return this;
    }

    /** Add a field and begin an object value for it (chain with {@link #endObject()}). */
    public JsonBuilder addFieldObject(String key) {
        addKey(key);
        return beginObject();
    }

    /** Add a field and begin an array value for it (chain with {@link #endArray()}). */
    public JsonBuilder addFieldArray(String key) {
        addKey(key);
        return beginArray();
    }

    /** Write an object key and the following colon, leaving the value slot open. */
    public JsonBuilder addKey(String key) {
        if (key == null) {
            throw new SimdjsonError(ErrorCode.STRING_ERROR);
        }
        peekObject();
        separateObjectMember();
        internals.escapeAndAppendWithQuotes(key);
        internals.appendColon();
        pendingObjectValue = true;
        return this;
    }

    /** Alias for {@link #addKey(String)}. */
    public JsonBuilder beginKey(String key) {
        return addKey(key);
    }

    /**
     * Begin an object value in an array item slot, or as the value that follows an
     * {@link #addKey}. Chain with {@link #endObject()}.
     */
    public JsonBuilder addObjectValue() {
        return beginObject();
    }

    /**
     * Begin an array value in an array item slot, or as the value that follows an
     * {@link #addKey}. Chain with {@link #endArray()}.
     */
    public JsonBuilder addArrayValue() {
        return beginArray();
    }

    /** Add a string value to an array, or as the object value that follows an {@link #addKey}. */
    public JsonBuilder addStringValue(CharSequence value) {
        separateValue();
        internals.escapeAndAppendWithQuotes(value);
        afterValue();
        return this;
    }

    /** Add a raw (verbatim) value. */
    public JsonBuilder addRawValue(CharSequence rawJson) {
        separateValue();
        internals.appendRaw(rawJson);
        afterValue();
        return this;
    }

    /** Add a numeric ({@code long}) value. */
    public JsonBuilder addValue(long value) {
        separateValue();
        internals.append(value);
        afterValue();
        return this;
    }

    /** Add an unsigned numeric value (raw {@code long} bit pattern). */
    public JsonBuilder addValueUint64(long value) {
        separateValue();
        internals.appendUint64(value);
        afterValue();
        return this;
    }

    /** Add a {@code double} value. */
    public JsonBuilder addValue(double value) {
        separateValue();
        internals.append(value);
        afterValue();
        return this;
    }

    /** Add a {@code boolean} value. */
    public JsonBuilder addValue(boolean value) {
        separateValue();
        internals.append(value);
        afterValue();
        return this;
    }

    /** Add a {@code null} value. */
    public JsonBuilder addValueNull() {
        separateValue();
        internals.appendNull();
        afterValue();
        return this;
    }

    /** Finish the document, closing any still-open containers. */
    public JsonBuilder finish() {
        while (stack.size() > 1) {
            Context top = stack.peek();
            if (top.kind == '{') {
                endContainer('{');
            } else {
                endContainer('[');
            }
        }
        closed = true;
        return this;
    }

    /** The completed JSON document (auto-finishing if containers are open). */
    @Override
    public String toString() {
        if (!closed) {
            finish();
        }
        return internals.toString();
    }

    /** The number of currently open containers (0 after {@link #finish()}). */
    public int depth() {
        return stack.size() - 1;
    }

    /** The underlying string builder. */
    public JsonStringBuilder internals() {
        return internals;
    }

    // ------------------------------------------------------------------
    // Internal state machine
    // ------------------------------------------------------------------

    private JsonBuilder beginContainer(char kind) {
        Context parent = stack.peek();
        if (parent.kind == '[') {
            if (parent.hasItems) {
                internals.appendComma();
            }
        }
        internals.append(kind);
        stack.push(new Context(kind));
        pendingObjectValue = false;
        return this;
    }

    private JsonBuilder endContainer(char kind) {
        Context top = stack.peek();
        if (top.kind == '\0') {
            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
        if (top.kind != kind) {
            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
        stack.pop();
        internals.append(kind == '{' ? '}' : ']');
        pendingObjectValue = false;
        if (stack.size() >= 2) {
            stack.peek().hasItems = true;
        }
        return this;
    }

    /** Emit the comma separating members of the current object before a new key. */
    private void separateObjectMember() {
        Context top = stack.peek();
        if (top.hasItems) {
            internals.appendComma();
        }
    }

    /**
     * Emit the comma separating an array item (or {@code null} for an object value
     * whose key was already written, or for a root value). Also guards against adding
     * a bare value inside an object where no key was supplied.
     */
    private void separateValue() {
        Context top = stack.peek();
        if (top.kind == '{') {
            if (!pendingObjectValue) {
                throw new SimdjsonError(ErrorCode.TAPE_ERROR);
            }
            pendingObjectValue = false;
            return;
        }
        if (top.kind == '[') {
            if (top.hasItems) {
                internals.appendComma();
            }
            return;
        }
        // ROOT: a second top-level value is invalid.
        if (top.hasItems) {
            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
    }

    private void afterValue() {
        stack.peek().hasItems = true;
        pendingObjectValue = false;
    }

    private void peekObject() {
        if (stack.peek().kind != '{') {
            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
    }
}