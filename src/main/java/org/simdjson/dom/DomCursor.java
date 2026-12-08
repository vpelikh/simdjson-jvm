package org.simdjson.dom;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.TapeRef;
import org.simdjson.internal.TapeType;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/**
 * A reusable, allocation-light cursor over a parsed DOM subtree.
 *
 * <p><strong>Why this exists.</strong> {@link DomElement}, {@link DomArray} and {@link DomObject}
 * hand out a fresh wrapper object every time a child or member is visited. Those wrappers are tiny,
 * but they cross a call boundary, so escape analysis cannot remove them: walking a 1 MB document
 * through the view API produces hundreds of kilobytes of short-lived objects per pass. C++ does not
 * pay this because {@code simdjson::dom::element} is a trivially-copyable value, so iterating is
 * register work; a Java class cannot be passed by value, so the value-shaped equivalent here is a
 * single mutable position that is stepped instead of a chain of objects that is produced. This is a
 * JVM-specific surface with no direct C++ counterpart — it plays the role C++ gives to
 * {@code element} and {@code array_iterator} values.
 *
 * <p><strong>Shape.</strong> The cursor always sits on exactly one element. Navigation mirrors the
 * structure rather than the iterator protocol: {@link #firstChild()} enters the container the cursor
 * sits on, {@link #nextSibling()} moves to the following child or member value, {@link #parent()}
 * steps back out onto the containing element, and {@link #nextInPreOrder()} collapses the three into
 * one flat walk. Reading the current element uses the same typed accessors as {@link DomElement}
 * ({@link #getString()}, {@link #getInt64()}, {@link #getDouble()}, …) with the same
 * {@link ErrorCode#INCORRECT_TYPE} contracts, plus {@link #type()} for dispatch.
 *
 * <p>Inside an object the cursor sits on <em>member values</em>; the name is reachable via
 * {@link #key()} and, when a name test must not allocate, {@link #keyLength()} and
 * {@link #keyEqualsBytes(byte[])} — the same zero-decoding comparison idiom as
 * {@link KeyValuePair#keyEqualsBytes(byte[])}.
 *
 * <p><strong>Lifetime and reuse.</strong> Like every other DOM view, a cursor borrows parser-owned
 * memory: positions are valid until the owning {@link DomParser} parses again or is closed. One
 * cursor serves any number of traversals and documents through {@link #reset(DomElement)}: stepping
 * allocates nothing per node, and the only allocation is the ancestor stack sized on first descent
 * ({@code DomTraversalBenchmark} measures ~640 bytes per sweep of twitter.json against ~590 KB for the
 * equivalent recursive view walk, independent of document size). Cursor state is <em>not</em> a
 * snapshot — "copying" a cursor means calling {@code reset} on a second instance.
 *
 * <p><strong>When to reach for it.</strong> The cursor trades ergonomics for allocation and, on deeply
 * nested object graphs, throughput ({@code DomTraversalBenchmark}: 2.58x on citm_catalog.json, parity
 * on twitter.json). On a wide, shallow array of scalars the plain {@code DomArray} foreach is faster
 * (0.81x for the cursor there) because TLAB bump-allocation of short-lived views is genuinely cheap —
 * so a one-off sweep of a flat array is not the case for this class. Its place is long-lived or reused
 * traversals and allocation-sensitive serving paths, where the removed garbage shows up as fewer young
 * collections rather than as peak ops/s.
 *
 * <p><strong>Not thread safe</strong>, in the same way {@link DomParser} is not.
 *
 * <pre>{@code
 * // Flat pre-order sweep: count scalars without producing per-element objects.
 * long scalars = 0;
 * DomCursor c = root.cursor();                 // sits on the root
 * do {
 *     switch (c.type()) {
 *         case ARRAY:
 *         case OBJECT: break;                  // containers are visited, not counted
 *         default: scalars++;
 *     }
 * } while (c.nextInPreOrder());
 *
 * // Manual descent: scan one object's members, testing names without decoding them.
 * byte[] COUNT = "count".getBytes(StandardCharsets.UTF_8);
 * long total = 0;
 * DomCursor c = doc.atKey("search_metadata").cursor();
 * if (c.firstChild()) {
 *     do {
 *         if (c.keyEqualsBytes(COUNT)) {
 *             total += c.getInt64();
 *         }
 *     } while (c.nextSibling());
 * }
 * }</pre>
 *
 * @see DomElement#cursor()
 */
public final class DomCursor {

    /** Ancestor-stack capacity of a fresh cursor; grown on demand and never shrunk. */
    private static final int INITIAL_DEPTH_CAPACITY = 32;

    /** Tape owner, or {@code null} while the cursor is unpositioned (before the first reset). */
    private Document doc;

    /** The owner's tape, cached by {@link #reset(DomElement)} so stepping reads slots directly. */
    private MemorySegment tape;

    /** Tape slot of the element the cursor sits on. */
    private long index;

    /** How many containers have been entered below the positioned element (ancestor stack height). */
    private int depth;

    /**
     * Set once {@link #nextInPreOrder()} unwinds past the traversal root, so a finished walk stays
     * finished rather than silently restarting; cleared by {@link #reset(DomElement)} and by any
     * explicit move onto another element.
     */
    private boolean exhausted;

    /**
     * Ancestor stack. Frame {@code d} describes the container entered by the {@code d}-th
     * {@link #firstChild()}: its own tape slot (so {@link #parent()} can step back onto it), the
     * exclusive upper bound of its contents (closing bracket slot minus one — the convention shared by
     * {@code DomArray.ArrayIterator} and {@code DomObject.ObjectIterator}), and whether it is an
     * object rather than an array. Arrays store children directly, so a sibling is simply
     * {@code afterElement()}; objects store {@code key, value} pairs, so a member value lives one slot
     * past its key and the next member starts one slot past the current key.
     */
    private long[] containerSlots;
    private long[] contentEnds;
    private boolean[] objectContainers;

    /**
     * Create an unpositioned cursor; call {@link #reset(DomElement)} before navigating. Intended for
     * callers that keep one cursor per thread and traverse repeatedly.
     */
    public DomCursor() {
        this.containerSlots = new long[INITIAL_DEPTH_CAPACITY];
        this.contentEnds = new long[INITIAL_DEPTH_CAPACITY];
        this.objectContainers = new boolean[INITIAL_DEPTH_CAPACITY];
    }

    /**
     * Create a cursor positioned on {@code root}.
     *
     * @param root the element to sit on
     * @throws SimdjsonError if {@code root} is detached (has no backing tape)
     * @throws NullPointerException if {@code root} is {@code null}
     */
    public DomCursor(DomElement root) {
        this();
        reset(root);
    }

    /**
     * Position the cursor on {@code root}, discarding the previous traversal state. The ancestor
     * stack is kept rather than reallocated, so repeated traversals through one cursor allocate
     * nothing.
     *
     * @param root the element to sit on
     * @return this cursor, for chaining
     * @throws SimdjsonError if {@code root} is detached (has no backing tape)
     * @throws NullPointerException if {@code root} is {@code null}
     */
    public DomCursor reset(DomElement root) {
        Objects.requireNonNull(root, "root");
        TapeRef ref = root.tape();
        if (ref == null) {
            throw new SimdjsonError(ErrorCode.UNEXPECTED_ERROR);   // detached view: nothing to point at
        }
        this.doc = ref.doc();
        this.tape = this.doc.tape();
        this.index = ref.jsonIndex();
        this.depth = 0;
        this.exhausted = false;
        return this;
    }

    // ---------------------------------------------------------------- navigation

    /**
     * Move onto the element's first child. Does nothing when the cursor sits on a scalar or on an
     * empty container.
     *
     * @return {@code true} if the cursor now sits on the first child (array element or object member
     *         value); {@code false} if it did not move
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public boolean firstChild() {
        requirePositioned();
        TapeType tag = TapeRef.typeAt(tape, index);
        boolean object = tag == TapeType.START_OBJECT;
        if (!object && tag != TapeType.START_ARRAY) {
            return false;                                          // scalar: no children
        }
        // The saturated child count doubles as the emptiness test: 0 means "{}" or "[]".
        if (TapeRef.scopeCountAt(tape, index) == 0) {
            return false;
        }
        long start = index;
        growStack(depth);
        exhausted = false;
        containerSlots[depth] = start;
        contentEnds[depth] = TapeRef.matchingBraceAt(tape, start) - 1L;   // exclusive, iterator rule
        objectContainers[depth] = object;
        depth++;
        index = start + 1L + (object ? 1L : 0L);                  // objects: step over the key slot
        return true;
    }

    /**
     * Move to the next child of the container the cursor is inside, i.e. the sibling of the element it
     * sits on. While the cursor is at the traversal root (no container entered) there is no sibling and
     * it does not move.
     *
     * @return {@code true} if the cursor moved to the next array element / member value
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public boolean nextSibling() {
        requirePositioned();
        if (depth == 0) {
            return false;
        }
        int frame = depth - 1;
        long candidate = TapeRef.afterElementAt(tape, index);       // end of this element's subtree
        if (candidate >= contentEnds[frame]) {
            return false;                                           // last child reached
        }
        // Inside an object the slot reached is the *next key*; sit on its value.
        index = candidate + (objectContainers[frame] ? 1L : 0L);
        exhausted = false;
        return true;
    }

    /**
     * Step back out onto the element's container, leaving the cursor sitting on that container.
     *
     * @return {@code true} if a level was popped, {@code false} at the traversal root
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public boolean parent() {
        requirePositioned();
        if (depth == 0) {
            return false;
        }
        depth--;
        index = containerSlots[depth];
        exhausted = false;
        return true;
    }

    /**
     * Advance one element in pre-order: down into children first, then to the next sibling, unwinding
     * containers as needed. Containers are visited themselves before their children, so the cursor is
     * on any given container exactly once per traversal, on entry. This is the flat form of
     * {@link #firstChild()}/{@link #nextSibling()}/{@link #parent()} and suffices for whole-document
     * sweeps:
     *
     * <pre>{@code
     * for (DomCursor c = root.cursor(); ; ) {
     *     handle(c);
     *     if (!c.nextInPreOrder()) {
     *         break;
     *     }
     * }
     * }</pre>
     *
     * <p>Exhaustion is sticky: once the walk reports {@code false} it keeps doing so, so probing a
     *     finished cursor cannot silently re-visit elements and double-count them. {@link #reset} (or
     *     {@link DomElement#cursor()}) starts a fresh traversal, and any successful explicit
     *     {@link #firstChild()}/{@link #nextSibling()}/{@link #parent()} move clears the state as well,
     *     since it deliberately repositions the cursor.
     *
     * @return {@code true} if the cursor moved to the next element of the subtree it was positioned
     *         on; {@code false} once that subtree is exhausted, leaving the cursor on the traversal
     *         root and {@linkplain #isExhausted() exhausted}
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public boolean nextInPreOrder() {
        requirePositioned();
        if (exhausted) {
            return false;                                       // a completed walk does not restart
        }
        if (firstChild()) {
            return true;
        }
        // No child to descend into: walk sideways until one level yields a sibling, unwinding as each
        // container runs out. The traversal ends when the root's own level yields nothing more.
        while (true) {
            if (nextSibling()) {
                return true;
            }
            if (!parent()) {
                exhausted = true;                               // position deliberately left on the root
                return false;
            }
        }
    }

    /**
     * Whether {@link #nextInPreOrder()} has already unwound past the traversal root. The cursor keeps
     * pointing at the root either way, so this only distinguishes "not walked yet" from "walked to
     * completion"; repeated {@link #nextInPreOrder()} calls keep reporting {@code false} until the
     * cursor is repositioned.
     *
     * @return {@code true} if the pre-order walk over the current subtree has finished
     */
    public boolean isExhausted() {
        return exhausted;
    }

    /**
     * How many containers deep below the traversal root the cursor currently sits.
     *
     * @return 0 when sitting on the element {@link #reset(DomElement)} was given, increasing with each
     *         successful {@link #firstChild()}
     */
    public int depth() {
        return depth;
    }

    /**
     * Whether the cursor is positioned, i.e. {@link #reset(DomElement)} or a positioning constructor
     * has run. Unpositioned cursors reject navigation and reads.
     *
     * @return {@code true} if positioned
     */
    public boolean isPositioned() {
        return doc != null;
    }

    // ---------------------------------------------------------------- current element

    /**
     * The JSON type of the element the cursor sits on: the same mapping as {@link DomElement#type()},
     * resolved from the tape tag without producing a view.
     *
     * @return the element's {@link ElementType}
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public ElementType type() {
        requirePositioned();
        return DomElement.elementTypeAt(TapeRef.typeAt(tape, index));
    }

    /**
     * The number of immediate children when the cursor sits on a container, 0 otherwise. As with
     * {@link DomArray#size()} and {@link DomObject#size()} the value saturates at {@code 0xFFFFFF}, so
     * a larger container reports {@code 0xFFFFFF}.
     *
     * @return the child count, or 0 for scalars
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public int size() {
        requirePositioned();
        TapeType tag = TapeRef.typeAt(tape, index);
        return (tag == TapeType.START_ARRAY || tag == TapeType.START_OBJECT)
                ? TapeRef.scopeCountAt(tape, index)
                : 0;
    }

    /**
     * The tape slot the cursor sits on, exposed for callers that track positions themselves (two-pass
     * correlation, parking a position while iterating elsewhere). Slots identify an element within one
     * document and, like every position here, stop being valid once the parser parses again.
     *
     * @return the raw tape index, or -1 when unpositioned
     */
    public long tapeIndex() {
        return doc == null ? -1L : index;
    }

    /**
     * A {@link DomElement} view of the current element, for interop with APIs that take elements
     * ({@link DomElement#atKey(String)}, {@link DomElement#toJsonString()}, conversion, …). Stepping
     * and type queries never build one; materialising a value (this method, {@link #getString()},
     * {@link #getInt64()}, {@link #key()}, …) routes through the shared view implementation on
     * purpose, so type checks and range errors cannot drift apart between the two surfaces.
     *
     * @return a view positioned identically to the cursor
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public DomElement element() {
        requirePositioned();
        return new DomElement(new TapeRef(doc, index));
    }

    // ---------------------------------------------------------------- typed reads
    // Each accessor delegates to the identically named DomElement method so the two surfaces cannot
    // drift apart on type checks, unsigned-range errors or bigint policy. The intermediate view stays
    // confined to the callee, so it is normally scalarised.

    /**
     * Read the current element as a string.
     *
     * @return the unescaped string value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the element is not a string
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public String getString() {
        return element().getString();
    }

    /**
     * The byte length of the current string element, without materialising it.
     *
     * @return the UTF-8 length in bytes
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the element is not a string
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public int getStringLength() {
        return element().getStringLength();
    }

    /**
     * Read the current element as a signed 64-bit integer.
     *
     * @return the integer value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the element is not an integer, or
     *         {@link ErrorCode#NUMBER_OUT_OF_RANGE} for an unsigned value above {@link Long#MAX_VALUE}
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public long getInt64() {
        return element().getInt64();
    }

    /**
     * Read the current element as an unsigned 64-bit integer, as a {@code long} bit pattern.
     *
     * @return the unsigned value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the element is not an integer, or
     *         {@link ErrorCode#NUMBER_OUT_OF_RANGE} if it is negative
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public long getUint64() {
        return element().getUint64();
    }

    /**
     * Read the current element as a double.
     *
     * @return the numeric value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the element is not a number
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public double getDouble() {
        return element().getDouble();
    }

    /**
     * Read the current element as a boolean.
     *
     * @return the boolean value
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the element is not a boolean
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public boolean getBool() {
        return element().getBool();
    }

    /**
     * Read the current element as a big integer (a raw digit string).
     *
     * @return the digits
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the element is not a big integer
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public String getBigint() {
        return element().getBigint();
    }

    /**
     * Whether the cursor sits on a JSON {@code null}.
     *
     * @return {@code true} for {@code null}
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public boolean isNull() {
        requirePositioned();
        return TapeRef.isNullAt(tape, index);
    }

    // ---------------------------------------------------------------- member names

    /**
     * Whether the cursor sits on an object member's value, i.e. whether a member name is available.
     * Array elements and the traversal root itself have no key.
     *
     * @return {@code true} inside an object
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public boolean hasKey() {
        requirePositioned();
        return depth > 0 && objectContainers[depth - 1];
    }

    /**
     * The unescaped name of the object member the cursor sits on. Decodes a {@link String}: prefer
     * {@link #keyEqualsBytes(byte[])} when the name is only being tested against a known constant, as
     * that compares the stored bytes directly.
     *
     * @return the member name
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the cursor is not on an object
     *         member value (an array element, or the traversal root)
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public String key() {
        requirePositioned();
        return new TapeRef(doc, keySlot()).getString();
    }

    /**
     * The byte length of the member name, read straight from the string buffer.
     *
     * @return the UTF-8 length of the unescaped name
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the cursor is not on an object
     *         member value
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public int keyLength() {
        requirePositioned();
        return new TapeRef(doc, keySlot()).getStringLength();
    }

    /**
     * Compare the member name against {@code utf8} without decoding it — the same zero-allocation
     * filter as {@link KeyValuePair#keyEqualsBytes(byte[])}, and the intended way to select fields by
     * name in a hot loop. Both sides are compared as the <em>unescaped</em> UTF-8 bytes the parser
     * stored.
     *
     * @param utf8 the probe name, UTF-8 encoded by the caller (typically a hoisted constant)
     * @return {@code true} if this member's name equals {@code utf8}
     * @throws SimdjsonError with {@link ErrorCode#INCORRECT_TYPE} if the cursor is not on an object
     *         member value
     * @throws NullPointerException if {@code utf8} is {@code null}
     * @throws IllegalStateException if the cursor is unpositioned
     */
    public boolean keyEqualsBytes(byte[] utf8) {
        requirePositioned();
        Objects.requireNonNull(utf8, "utf8");
        return new TapeRef(doc, keySlot()).keyEquals(utf8);
    }

    // ---------------------------------------------------------------- internals

    /** The tape slot holding the current member's key name. */
    private long keySlot() {
        if (depth == 0 || !objectContainers[depth - 1]) {
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);      // not an object member
        }
        return index - 1;
    }

    private void requirePositioned() {
        if (doc == null) {
            throw new IllegalStateException(
                    "cursor is not positioned; call reset(element) or DomElement.cursor() first");
        }
    }

    /** Ensure frame {@code needed} of the ancestor stack exists; capacity only ever grows. */
    private void growStack(int needed) {
        if (needed < containerSlots.length) {
            return;
        }
        int capacity = containerSlots.length;
        while (capacity <= needed) {
            capacity <<= 1;
        }
        long[] slots = new long[capacity];
        long[] ends = new long[capacity];
        boolean[] objects = new boolean[capacity];
        System.arraycopy(containerSlots, 0, slots, 0, containerSlots.length);
        System.arraycopy(contentEnds, 0, ends, 0, contentEnds.length);
        System.arraycopy(objectContainers, 0, objects, 0, objectContainers.length);
        containerSlots = slots;
        contentEnds = ends;
        objectContainers = objects;
    }

    /**
     * Diagnostic rendering of the cursor position (tape slot, depth, type). Intentionally not a JSON
     * dump, which would require an {@link #element()} view.
     *
     * @return a short debug string
     */
    @Override
    public String toString() {
        if (doc == null) {
            return "DomCursor[unpositioned]";
        }
        return "DomCursor[slot=" + index + ", depth=" + depth + ", type=" + type() + "]";
    }
}
