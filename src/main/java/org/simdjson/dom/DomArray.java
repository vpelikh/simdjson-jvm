package org.simdjson.dom;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.TapeRef;
import org.simdjson.internal.JsonPathUtil;
import org.simdjson.internal.JsonPointerUtil;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A JSON array: an iterable over its immediate child {@link DomElement}s.
 *
 * <p>1:1 port of the C++ {@code simdjson::dom::array} ({@code dom/array.h},
 * {@code array-inl.h}). It is a thin, type-safe wrapper around a {@link TapeRef} pointing
 * at the array's {@code [} start entry; it holds no parsing logic.
 *
 * <p>Iteration is over the array's immediate children (values are written in order on the
 * tape), matching C++ {@code array::begin()}/{@code end()}.
 */
public final class DomArray implements Iterable<DomElement> {

    private final TapeRef tape;

    /**
     * The underlying tape reference to this array's start entry.
     *
     * @return the backing tape reference (for internal/iteration use)
     */
    TapeRef tape() {
        return tape;
    }

    /**
     * Create an invalid, empty array (no backing tape reference).
     */
    public DomArray() {
        this.tape = null;
    }

    DomArray(TapeRef tape) {
        this.tape = Objects.requireNonNull(tape, "tape");
    }

    /**
     * Return an iterator positioned at the first array element.
     *
     * @return an iterator over the array's child elements
     */
    @Override
    public Iterator<DomElement> iterator() {
        // begin(): index just past the '['. end(): the ']' entry (matchingBraceIndex - 1).
        return new ArrayIterator(tape.doc(), tape.jsonIndex() + 1, tape.matchingBraceIndex());
    }

    /**
     * An iterator that visits the array's immediate elements in reverse order, allocation-free.
     *
     * <p>Port of {@code array::rbegin()} / {@code array::rend()} and
     * {@code array::reverse_iterator}. Increments are amortized O(1) over a complete traversal.
     *
     * @return an iterator over the array's child elements, last to first
     */
    public Iterator<DomElement> reverseIterator() {
        long arrayStart = tape.jsonIndex();
        TapeRef endTape = new TapeRef(tape.doc(), tape.matchingBraceIndex() - 1);
        return new ReverseArrayIterator(tape.doc(), endTape.beforeElement(arrayStart), arrayStart);
    }

    /**
     * A view of this array's elements in reverse order, suitable for a for-each loop.
     *
     * @return an {@link Iterable} visiting the child elements last to first
     */
    public Iterable<DomElement> reversed() {
        return this::reverseIterator;
    }

    /**
     * The number of immediate children in this array.
     *
     * <p>This is a saturated value with a maximum of {@code 0xFFFFFF}: if the value is
     * {@code 0xFFFFFF}, the size is {@code 0xFFFFFF} or greater.
     *
     * @return the number of elements
     */
    public int size() {
        return tape.scopeCount();
    }

    /**
     * Get the total number of tape slots used by this array.
     *
     * <p>Note this is not the same as {@link #size()}; since an element can use 1 or 2 tape
     * slots, this is only useful for computing the total size (including children
     * recursively) when the structure is known ahead of time.
     *
     * @return the number of tape slots
     */
    public long numberOfSlots() {
        return tape.matchingBraceIndex() - tape.jsonIndex();
    }

    /**
     * Get the value at the given index (linear time).
     *
     * @param index the element index
     * @return the element at that index
     * @throws SimdjsonError with {@link ErrorCode#INDEX_OUT_OF_BOUNDS} if the index is negative or
     *         larger than the array length
     */
    public DomElement at(long index) {
        long i = 0;
        for (DomElement element : this) {
            if (i == index) {
                return element;
            }
            i++;
        }
        throw new SimdjsonError(ErrorCode.INDEX_OUT_OF_BOUNDS);
    }

    /**
     * Get the value associated with the given JSON pointer (RFC 6901), treating this array
     * as the root of its own document.
     *
     * <p>Port of {@code array::at_pointer}.
     *
     * @param jsonPointer the RFC 6901 JSON pointer
     * @return the pointed-to element
     * @throws SimdjsonError with {@link ErrorCode#INDEX_OUT_OF_BOUNDS},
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
        // '-' means "the append position"; not supported because we return a real element.
        if (jsonPointer.equals("-")) {
            throw new SimdjsonError(ErrorCode.INDEX_OUT_OF_BOUNDS);
        }

        JsonPointerUtil.ArrayIndex parsed = JsonPointerUtil.parseArrayPrefix(jsonPointer);
        long arrayIndex = parsed.index();
        int consumed = parsed.consumedBytes();

        DomElement child = at(arrayIndex);
        if (consumed < jsonPointer.length()) {
            child = child.atPointer(jsonPointer.substring(consumed));
        }
        return child;
    }

    /**
     * Copy all immediate child elements into a new list.
     *
     * @return the array's child elements, in order
     */
    public List<DomElement> getValues() {
        List<DomElement> out = new ArrayList<>(size());
        for (DomElement element : this) {
            out.add(element);
        }
        return out;
    }

    /**
     * Get the value associated with the given JSONPath, treating this array as the root of its
     * own document.
     *
     * <p>Port of {@code array::at_path}. The JSONPath is first converted to a JSON pointer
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
     * <p>Port of {@code array::at_path_with_wildcard}. Supports {@code [*]}/{@code .*}
     * array wildcards, {@code [index]} and {@code .index} access, and nested {@code *}
     * through the child elements. The lone root selector {@code $} yields this array as
     * its single match, as the element lane {@code array::at_path_with_wildcard} delegates
     * to does.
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
                    // step to atPointer; plain index keys are unaffected by the escaping.
                    childValues.add(atPointer("/" + JsonPathUtil.escapeStepKey(key)));
                } catch (SimdjsonError e) {
                    // skip indexes that don't resolve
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
     * Copy all immediate child elements into the given list.
     *
     * @param out the list to append to (its capacity is grown to fit)
     * @return the same list, filled
     */
    public List<DomElement> getValues(List<DomElement> out) {
        Objects.requireNonNull(out, "out");
        for (DomElement element : this) {
            out.add(element);
        }
        return out;
    }

    /**
     * Port of {@code array::process_json_path_of_child_elements}. Recurse into each child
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
     * Forward iterator over an array's immediate child elements.
     */
    public static final class ArrayIterator implements Iterator<DomElement> {

        private long index;
        private final Document doc;
        private final long endIndex; // exclusive, the array's ']' entry

        ArrayIterator(Document doc, long firstIndex, long matchingBraceIndex) {
            this.doc = doc;
            this.index = firstIndex;
            this.endIndex = matchingBraceIndex - 1;
        }

        @Override
        public boolean hasNext() {
            return index < endIndex;
        }

        @Override
        public DomElement next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            TapeRef ref = new TapeRef(doc, index);
            DomElement current = new DomElement(ref);
            index = ref.afterElement();
            return current;
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException("remove");
        }
    }

    /**
     * Reverse iterator over an array's immediate child elements. Port of
     * {@code array::reverse_iterator}: it stores the array's start index and the current element's
     * start index, and walks backwards with {@link TapeRef#beforeElement(long)}.
     */
    static final class ReverseArrayIterator implements Iterator<DomElement> {

        private final Document doc;
        private long index; // start index of the element to return next (= arrayStart at rend())
        private final long arrayStart;

        ReverseArrayIterator(Document doc, long index, long arrayStart) {
            this.doc = doc;
            this.index = index;
            this.arrayStart = arrayStart;
        }

        @Override
        public boolean hasNext() {
            return index != arrayStart;
        }

        @Override
        public DomElement next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            TapeRef ref = new TapeRef(doc, index);
            DomElement current = new DomElement(ref);
            index = ref.beforeElement(arrayStart);
            return current;
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException("remove");
        }
    }
}
