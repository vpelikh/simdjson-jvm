package org.simdjson.dom;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.TapeRef;
import org.simdjson.internal.JsonPathUtil;
import org.simdjson.internal.JsonPointerUtil;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A JSON object: an iterable over its field {@link KeyValuePair}s (key + value).
 *
 * <p>1:1 port of the C++ {@code simdjson::dom::object} ({@code dom/object.h},
 * {@code object-inl.h}). A thin, type-safe wrapper around a {@link TapeRef} pointing at the
 * object's {@code \{} start entry; it holds no parsing logic.
 *
 * <p>Iteration yields each field's unescaped {@link KeyValuePair#key()} and
 * {@link KeyValuePair#value()}, in the order they appear on the tape. The pair borrows the key's
 * tape slot, so the key string is decoded on first use rather than per step: a walk that only
 * reads values never decodes a key, and a walk that filters on one can compare it without decoding
 * at all (see {@link KeyValuePair#keyEqualsBytes(byte[])} and {@link #atKey(String)}, which matches
 * keys by byte comparison for the same reason).
 */
public final class DomObject implements Iterable<KeyValuePair> {

    private final TapeRef tape;

    /**
     * The underlying tape reference to this object's start entry.
     *
     * @return the backing tape reference (for internal/iteration use)
     */
    TapeRef tape() {
        return tape;
    }

    /**
     * Create an invalid, empty object (no backing tape reference).
     */
    public DomObject() {
        this.tape = null;
    }

    DomObject(TapeRef tape) {
        this.tape = Objects.requireNonNull(tape, "tape");
    }

    /**
     * Return an iterator positioned at the first key/value pair.
     *
     * @return an iterator over the object's fields
     */
    @Override
    public Iterator<KeyValuePair> iterator() {
        return new ObjectIterator(tape.doc(), tape.jsonIndex() + 1, tape.matchingBraceIndex());
    }

    /**
     * The number of keys in this object.
     *
     * <p>This is a saturated value with a maximum of {@code 0xFFFFFF}: if the value is
     * {@code 0xFFFFFF}, the size is {@code 0xFFFFFF} or greater.
     *
     * @return the number of fields
     */
    public int size() {
        return tape.scopeCount();
    }

    /**
     * Get the value associated with the given key.
     *
     * <p>The key is matched against the <strong>unescaped</strong> JSON. This is linear time:
     * keys are checked one by one.
     *
     * @param key the field key to look up
     * @return the field value, or {@link ErrorCode#NO_SUCH_FIELD} if it does not exist
     */
    public DomElement atKey(String key) {
        Objects.requireNonNull(key, "key");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        // Mirror C++ object::at_key: walk the raw tape fields and byte-compare each key
        // against the probe (memcmp) without decoding candidate keys to String.
        Document doc = tape.doc();
        long i = tape.jsonIndex() + 1;
        long end = tape.matchingBraceIndex() - 1;
        while (i < end) {
            TapeRef keyRef = new TapeRef(doc, i);
            if (keyRef.keyEquals(keyBytes)) {
                return new DomElement(new TapeRef(doc, i + 1));
            }
            i = new TapeRef(doc, i + 1).afterElement();
        }
        throw new SimdjsonError(ErrorCode.NO_SUCH_FIELD);
    }

    /**
     * Get the value associated with the given key, comparing keys case-insensitively.
     *
     * <p>Case comparisons are only guaranteed to be handled correctly for ASCII strings.
     *
     * @param key the unescaped key to look up
     * @return the field value, or {@link ErrorCode#NO_SUCH_FIELD} if it does not exist
     */
    public DomElement atKeyCaseInsensitive(String key) {
        Objects.requireNonNull(key, "key");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        // Mirror C++ object::at_key_case_insensitive (key_equals_case_insensitive /
        // simdjson_strncasecmp): ASCII-fold byte compare per field, no key decode.
        Document doc = tape.doc();
        long i = tape.jsonIndex() + 1;
        long end = tape.matchingBraceIndex() - 1;
        while (i < end) {
            TapeRef keyRef = new TapeRef(doc, i);
            if (keyRef.keyEqualsIgnoreCaseAscii(keyBytes)) {
                return new DomElement(new TapeRef(doc, i + 1));
            }
            i = new TapeRef(doc, i + 1).afterElement();
        }
        throw new SimdjsonError(ErrorCode.NO_SUCH_FIELD);
    }

    /**
     * Get the value associated with the given key.
     *
     * <p>Convenience alias for {@link #atKey(String)}.
     *
     * @param key the unescaped key to look up
     * @return the field value
     * @throws SimdjsonError with {@link ErrorCode#NO_SUCH_FIELD} if the field does not exist
     */
    public DomElement get(String key) {
        return atKey(key);
    }

    /**
     * Get the value associated with the given JSON pointer (RFC 6901), treating this object
     * as the root of its own document.
     *
     * <p>Port of {@code object::at_pointer}, including handling of the empty key and the
     * {@code ~0}/{@code ~1} escape sequences.
     *
     * @param jsonPointer the RFC 6901 JSON pointer
     * @return the pointed-to element
     * @throws SimdjsonError with {@link ErrorCode#NO_SUCH_FIELD},
     *         {@link ErrorCode#INVALID_JSON_POINTER}, ...
     */
    public DomElement atPointer(String jsonPointer) {
        Objects.requireNonNull(jsonPointer, "jsonPointer");
        if (jsonPointer.isEmpty()) {
            return new DomElement(tape);
        }
        if (jsonPointer.charAt(0) != '/') {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        jsonPointer = jsonPointer.substring(1);
        int slash = jsonPointer.indexOf('/');
        String key = slash < 0 ? jsonPointer : jsonPointer.substring(0, slash);

        DomElement child;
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
            child = atKey(unescaped.toString());
        } else {
            child = atKey(key);
        }

        if (slash >= 0) {
            child = child.atPointer(jsonPointer.substring(slash));
        }
        return child;
    }

    /**
     * Copy all field values into a new list.
     *
     * @return the values of each key, in order
     */
    public List<DomElement> getValues() {
        List<DomElement> out = new ArrayList<>(size());
        for (KeyValuePair field : this) {
            out.add(field.value());
        }
        return out;
    }

    /**
     * Get the value associated with the given JSONPath, treating this object as the root of its
     * own document.
     *
     * <p>Port of {@code object::at_path}. The JSONPath is first converted to a JSON pointer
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
     * <p>Port of {@code object::at_path_with_wildcard}. Supports {@code [*]}/{@code .*}
     * object wildcards, {@code ['key']}/{@code ["key"]} and {@code .key} access, and nested
     * {@code *} through the child elements. The lone root selector {@code $} yields this
     * object as its single match, as the element lane {@code object::at_path_with_wildcard}
     * delegates to does.
     *
     * @param jsonPath the JSONPath expression (may start with {@code $})
     * @return the matching elements (possibly empty)
     * @throws SimdjsonError with {@link ErrorCode#INVALID_JSON_POINTER} if the path is malformed
     */
    public List<DomElement> atPathWithWildcard(String jsonPath) {
        Objects.requireNonNull(jsonPath, "jsonPath");
        if ("$".equals(jsonPath)) {
            return List.of(new DomElement(tape)); // the root selector names this node
        }
        // Validate the whole expression up front so an unterminated bracket-quoted key fails
        // eagerly, rather than being silently skipped when a wildcard walk visits no child.
        if (!JsonPathUtil.isValidJsonPath(jsonPath)) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        int i = 0;
        if (!jsonPath.isEmpty() && jsonPath.charAt(0) == '$') {
            i = 1;
        }
        if (i >= jsonPath.length() || (jsonPath.charAt(i) != '.' && jsonPath.charAt(i) != '[')) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }

        if (jsonPath.indexOf('*') >= 0) {
            List<DomElement> childValues = new ArrayList<>();
            // A bare [*] or .* returns all immediate values.
            if ((jsonPath.startsWith("[*]", i) && jsonPath.length() == i + 3)
                    || (jsonPath.startsWith(".*", i) && jsonPath.length() == i + 2)) {
                getValues(childValues);
                return childValues;
            }

            JsonPathUtil.PathStep step = JsonPathUtil.getNextKeyAndJsonPath(jsonPath);
            String key = step.key();
            jsonPath = step.rest();
            if (key.isEmpty()) {
                throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
            }

            if (key.equals("*")) {
                getValues(childValues);
            } else {
                try {
                    // Escape '~' and '/' like parse_wildcard_json_path does before handing the
                    // step to atPointer, which unescapes ~0/~1: an unescaped '/' would split the
                    // step into two pointer tokens (descend a.b instead of key "a/b") and an
                    // unescaped '~' would invalidate it (match nothing).
                    childValues.add(atPointer("/" + JsonPathUtil.escapeStepKey(key)));
                } catch (SimdjsonError e) {
                    // skip keys that don't resolve
                }
            }

            List<DomElement> result = new ArrayList<>();
            if (!childValues.isEmpty()) {
                processChildPaths(childValues, jsonPath, result);
            }
            return result;
        } else {
            // Without a wildcard the whole path still resolves segment by segment so that a
            // bracket-quoted key is the key without its quotes (upstream PR #2968): converting
            // the path as a whole would look up 'b' with its quotes and silently match nothing.
            String pointer = JsonPathUtil.toSplitPointer(jsonPath);
            if (pointer == null) {
                throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
            }
            return List.of(atPointer(pointer));
        }
    }

    /**
     * Copy all field values into the given list.
     *
     * @param out the list to append to
     * @return the same list, filled
     */
    public List<DomElement> getValues(List<DomElement> out) {
        Objects.requireNonNull(out, "out");
        for (KeyValuePair field : this) {
            out.add(field.value());
        }
        return out;
    }

    /**
     * Port of {@code object::process_json_path_of_child_elements}. Recurse into each child
     * element, accumulating the results of its {@code at_path_with_wildcard} for the given
     * {@code pathSuffix}; children whose recursion errors are skipped. An empty suffix means the
     * segments above consumed the path: it names each visited node itself — including scalars —
     * exactly like upstream PR #2963 moved the finished-path check ({@code step ==
     * path.steps.size()} with an empty tail pointer) ahead of the container-type gate in
     * {@code at_wildcard_json_path}, so keys such as {@code foo*} or {@code ['b*']} keep their
     * match instead of silently dropping it.
     */
    private void processChildPaths(List<DomElement> children, String pathSuffix, List<DomElement> accumulator) {
        if (pathSuffix.isEmpty()) {
            // A finished path names this node, whatever its type.
            accumulator.addAll(children);
            return;
        }
        for (DomElement child : children) {
            try {
                accumulator.addAll(child.atPathWithWildcard(pathSuffix));
            } catch (SimdjsonError e) {
                // skip children whose recursion errors
            }
        }
    }

    /**
     * Forward iterator over an object's key/value fields.
     */
    public static final class ObjectIterator implements Iterator<KeyValuePair> {

        private long index;
        private final Document doc;
        private final long endIndex; // exclusive, the object's '}' entry

        ObjectIterator(Document doc, long firstIndex, long matchingBraceIndex) {
            this.doc = doc;
            this.index = firstIndex;
            this.endIndex = matchingBraceIndex - 1;
        }

        @Override
        public boolean hasNext() {
            return index < endIndex;
        }

        @Override
        public KeyValuePair next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            // One step = one TapeRef + one DomElement + the pair. The key is NOT decoded here: the
            // pair carries its tape slot (KeyValuePair.key()), so value-only walks allocate no
            // String/byte[] per member -- see the profile-driven note on KeyValuePair. A string key
            // occupies exactly one tape slot, hence value index = key index + 1 (same assumption as
            // atKey above); the value's TapeRef doubles as the cursor step.
            long keyIndex = index;
            TapeRef valueRef = new TapeRef(doc, keyIndex + 1);
            index = valueRef.afterElement();
            return new KeyValuePair(doc, keyIndex, new DomElement(valueRef));
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException("remove");
        }
    }
}
