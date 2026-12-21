package org.simdjson.vector;

import org.simdjson.ErrorCode;
import org.simdjson.dom.Document;
import org.simdjson.generic.stage1.JsonStructuralIndexer;
import org.simdjson.generic.stage2.StringParsing;
import org.simdjson.generic.stage2.TapeBuilder;
import org.simdjson.internal.OpenContainer;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.Stage1Mode;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/**
 * The SIMD (Vector API) DOM parser.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::dom_parser_implementation}
 * instantiated for the SIMD kernels (e.g. {@code haswell}). Uses {@code jdk.incubator.vector}
 * through the static {@link Simd8} helpers over raw {@link jdk.incubator.vector.ByteVector}
 * registers. The Vector API degrades gracefully to per-lane scalar
 * execution on hosts without SIMD, so this is the library's single backend and the only DOM
 * parser implementation.
 *
 * <p>Unlike the C++ {@code dom_parser_implementation}, this class has no {@code is_array}
 * buffer: the recursive stage-2 walk does not need it (see the note on {@link #openContainers}).
 *
 * <p>This class owns the buffers shared between stage 1 and stage 2
 * ({@link #structuralIndexes()}, {@link #openContainers()}) as well as
 * the stage-1 input ({@link #buf()}/{@link #len()}) and the stage-2 output ({@link #doc()}).
 * The two-stage pipeline:
 * <ol>
 *   <li>{@link #stage1(MemorySegment, long, Stage1Mode)} scans the document, fills
 *       {@link #structuralIndexes()} and {@link #nStructuralIndexes};</li>
 *   <li>{@link #stage2(Document)} walks the structural indexes and builds the tape.
 *       {@link #stage2Next(Document)} is the parse_many counterpart.</li>
 * </ol>
 */
public final class DomParserImpl implements AutoCloseable {

    /** Owns the native backing segments of the parser buffers. */
    private Arena arena;

    /**
     * Structural indices passed from stage 1 to stage 2: a contiguous segment of
     * {@code uint32_t} values. {@code null} until {@link #setCapacity(long)} allocates it.
     */
    private MemorySegment structuralIndexes;

    /** Number of structural indices passed from stage 1 to stage 2. */
    private int nStructuralIndexes;

    /** Next structural index to parse. */
    private int nextStructuralIndex;

    /**
     * Tape location and element count of each open {@code &#123;} or {@code &#91;}. A
     * contiguous array of 8-byte {@code open_container} values ({@code tape_index} then
     * {@code count}, each a {@code uint32_t}), mirroring the C++
     * {@code std::unique_ptr<open_container[]>}. Access entries via
     * {@link OpenContainer}.
     */
    private MemorySegment openContainers;

    // Note: C++ dom_parser_implementation also owns an `is_array` buffer (one bool per depth,
     // "is the open container at this depth an array?"). It is used only by the flat, goto-based
     // json_iterator::scope_end, which needs it to pick the array vs object continuation after a
     // nested container closes. The Java stage-2 walk is recursive (objectBegin/arrayBegin each
     // own their continuation loop), so the continuation is encoded in the call stack and
     // is_array is never read. It was therefore removed rather than kept as dead state.
    //
    // A C++-style flat walk driven by an is_array-equivalent was implemented and benchmarked;
    // it is consistently slower (the per-token `switch (state)` indirect dispatch costs more than
    // the recursion it replaces). Recorded (with its provenance caveat) in
    // docs/perf/0004-flat-goto-stage2-walk-is-slower.md. Do not re-add is_array unless the walk
    // becomes flat.

    /** Buffer passed to stage 1. */
    private MemorySegment buf;

    /** Length passed to stage 1. */
    private long len;

    /** Document passed to stage 2. */
    private Document doc;

    /**
     * The maximum document length this parser supports. Buffers are large enough to
     * handle any document up to this length.
     */
    private long capacity;

    /**
     * The maximum depth (number of nested objects and arrays) supported by this
     * parser. Defaults to {@link SimdjsonConstants#DEFAULT_MAX_DEPTH}.
     */
    private long maxDepth;

    /** Whether to store big integers as strings instead of returning {@code BIGINT_ERROR}. */
    private boolean numberAsString;

    /**
     * Whether the input buffer passed to {@link #parse(MemorySegment, long, Document)} is
     * <em>not</em> padded to {@code len + SIMDJSON_PADDING} bytes. When true, stage 2
     * string parsing avoids reading past {@code buf + len}. Set only by the no-padding
     * DOM parse entry points; the default padded fast path leaves it false.
     */
    private boolean unpadded;

    /**
     * Create a parser. Capacity and max depth are allocated lazily via
     * {@link #setCapacity(long)} / {@link #setMaxDepth(long)}.
     */
    public DomParserImpl() {
        this(0, 0);
    }

    /**
     * Create a parser with pre-allocated buffers.
     *
     * <p>Unlike the no-arg constructor, this immediately allocates the parser buffers at
     * the given capacity and max depth via {@link #setCapacity(long)} /
     * {@link #setMaxDepth(long)}. If the capacity or depth exceeds the respective
     * simdjson limit, the corresponding setter returns {@link ErrorCode#CAPACITY} and the
     * field is left at zero until a valid value is set.
     *
     * @param capacity initial capacity in bytes
     * @param maxDepth initial max depth
     */
    public DomParserImpl(long capacity, long maxDepth) {
        this.capacity = capacity;
        this.maxDepth = maxDepth;
        // setCapacity/setMaxDepth leave the field at the requested value on failure;
        // reset it to zero so a rejected capacity or depth is not left half-applied.
        if (setCapacity(capacity) != ErrorCode.SUCCESS) {
            setCapacityValue(0);
        }
        if (setMaxDepth(maxDepth) != ErrorCode.SUCCESS) {
            setMaxDepthValue(0);
        }
    }

    /**
     * The largest document this parser can support without reallocating.
     *
     * @return current capacity, in bytes
     */
    public long capacity() {
        return capacity;
    }

    /**
     * The maximum level of nested objects and arrays supported by this parser.
     *
     * @return maximum depth
     */
    public long maxDepth() {
        return maxDepth;
    }

    private void setCapacityValue(long capacity) {
        this.capacity = capacity;
    }

    private void setMaxDepthValue(long maxDepth) {
        this.maxDepth = maxDepth;
    }

    /**
     * Run a full JSON parse on a single document (stage1 + stage2).
     *
     * <p>Guaranteed only to be called when {@code capacity() >= len}. This is the
     * template method: it invokes {@link #stage1(MemorySegment, long, Stage1Mode)}
     * followed by {@link #stage2(Document)}, delegating the real work to the kernels.
     *
     * @param buf the JSON document to parse (may be called with up to
     *        {@code len + SIMDJSON_PADDING} readable bytes)
     * @param len the length of the JSON document
     * @param doc the document to output to
     * @return {@link ErrorCode#SUCCESS} if there was no error, otherwise the error code
     */
    public ErrorCode parse(MemorySegment buf, long len, Document doc) {
        ErrorCode err = stage1(buf, len, Stage1Mode.REGULAR);
        if (err != ErrorCode.SUCCESS) {
            return err;
        }
        return stage2(Objects.requireNonNull(doc, "doc"));
    }

    /**
     * Stage 1 of the document parser.
     *
     * <p>Guaranteed only to be called when {@code capacity() >= len}.
     *
     * <p><b>Buffer padding requirement.</b> The input segment {@code buf} must expose at
     * least {@code len + SIMDJSON_PADDING} readable bytes, with the trailing
     * {@code SIMDJSON_PADDING} bytes readable and zero-filled beyond the JSON content. This
     * mirrors the C++ contract: {@code dom_parser_implementation::stage1} reads past the last
     * JSON byte (the SIMD indexer always processes whole 64-byte tail blocks), relying on
     * the caller to supply a padded buffer such as {@link org.simdjson.PaddedString} or
     * {@code PaddedInput}. Faithful to C++, this method
     * does <em>not</em> bounds-check those tail reads. Callers passing an unpadded segment
     * (exactly {@code len} bytes) may observe out-of-bounds access.
     *
     * @param buf the JSON document to parse; must be backed by {@code len + SIMDJSON_PADDING}
     *        zero-padded readable bytes
     * @param len the length of the JSON document
     * @param streaming whether this is being called by {@code parser::parse_many} (see
     *        {@link Stage1Mode})
     * @return {@link ErrorCode#SUCCESS} if there was no error, otherwise the error code
     */
    public ErrorCode stage1(MemorySegment buf, long len, Stage1Mode streaming) {
        setBuf(Objects.requireNonNull(buf, "buf"));
        setLen(len);
        MemorySegment structural = structuralIndexes();
        if (structural == null) {
            return ErrorCode.CAPACITY;
        }
        if (len > capacity()) {
            return ErrorCode.CAPACITY;
        }
        ErrorCode err = JsonStructuralIndexer.index(buf, len, structural, streaming, v -> setNStructuralIndexes((int) v));
        if (err != ErrorCode.SUCCESS) {
            return err;
        }
        setNextStructuralIndex(0);
        return ErrorCode.SUCCESS;
    }

    /**
     * Stage 2 of the document parser. Called after
     * {@link #stage1(MemorySegment, long, Stage1Mode)}.
     *
     * @param doc the document to output to
     * @return {@link ErrorCode#SUCCESS} if there was no error, otherwise the error code
     */
    public ErrorCode stage2(Document doc) {
        setDoc(Objects.requireNonNull(doc, "doc"));
        return TapeBuilder.parseDocument(this, doc, false);
    }

    /**
     * Stage 2 of the document parser for {@code parser::parse_many}. Guaranteed only to
     * be called after {@link #stage1(MemorySegment, long, Stage1Mode)}.
     *
     * @param doc the document to output to
     * @return {@link ErrorCode#SUCCESS} if there was no error, {@link ErrorCode#EMPTY} if
     *         all documents have been parsed
     */
    public ErrorCode stage2Next(Document doc) {
        setDoc(Objects.requireNonNull(doc, "doc"));
        return TapeBuilder.parseDocument(this, doc, true);
    }

    /**
     * Unescape a valid UTF-8 string from {@code src} to {@code dst}, stopping at a final
     * unescaped quote. A non-hot path hook (the hot path uses a static
     * {@code StringParsing} utility).
     *
     * @param src segment beginning at a valid UTF-8 JSON string that must end with an
     *        unescaped quote
     * @param srcOffset offset within {@code src} of the beginning of the string
     * @param dst segment for the unescaped result (large enough to hold it)
     * @param dstOffset offset within {@code dst} to write the result
     * @param allowReplacement whether to allow a replacement character when the UTF-8
     *        contains unmatched surrogate pairs
     * @return the end of the written region in {@code dst} (exclusive, absolute offset within
     *         {@code dst}), or {@code -1} on error
     */
    public int parseString(MemorySegment src, long srcOffset, MemorySegment dst, long dstOffset,
                           boolean allowReplacement) {
        // Pass the offsets straight through: asSlice would allocate a view object per string.
        // parseString already returns an absolute position within dst, so no dstOffset re-add.
        long end = StringParsing.parseString(src, srcOffset, dst, dstOffset, allowReplacement);
        return end < 0 ? -1 : (int) end;
    }

    /**
     * Bounds-safe {@link #parseString} for a source buffer that is not padded to
     * {@code SIMDJSON_PADDING} past the end. Port of C++ {@code stringparsing::parse_string_safe}
     * (see {@code tape_builder::visit_string} for the UNPADDED path).
     *
     * @param src segment beginning at a valid UTF-8 JSON string terminated by an unescaped quote
     * @param srcOffset offset within {@code src} of the beginning of the string
     * @param dst segment for the unescaped result (large enough to hold it)
     * @param dstOffset offset within {@code dst} to write the result
     * @param allowReplacement whether to allow a replacement character on unmatched surrogates
     * @param bufEnd one past the last readable source byte ({@code buf + len})
     * @return the end of the written region in {@code dst} (exclusive, absolute offset within
     *         {@code dst}), or {@code -1} on error
     */
    public int parseStringSafe(MemorySegment src, long srcOffset, MemorySegment dst, long dstOffset,
                               boolean allowReplacement, long bufEnd) {
        // Offsets are passed straight through: asSlice would allocate a view per string.
        long end = StringParsing.parseStringSafe(src, srcOffset, dst, dstOffset, allowReplacement, bufEnd);
        return end < 0 ? -1 : (int) end;
    }

    /**
     * Unescape a possibly-invalid UTF-8 string from {@code src} to {@code dst}, stopping
     * at a final unescaped quote. A non-hot path hook.
     *
     * @param src segment beginning at a possibly invalid UTF-8 JSON string that must end
     *        with an unescaped quote
     * @param srcOffset offset within {@code src} of the beginning of the string
     * @param dst segment for the unescaped result (large enough to hold it)
     * @param dstOffset offset within {@code dst} to write the result
     * @return the end of the written region in {@code dst} (exclusive, absolute offset within
     *         {@code dst}), or {@code -1} on error
     */
    public int parseWobblyString(MemorySegment src, long srcOffset, MemorySegment dst, long dstOffset) {
        long end = StringParsing.parseWobblyString(src, srcOffset, dst, dstOffset);
        return end < 0 ? -1 : (int) end;
    }

    /**
     * Change the capacity of this parser.
     *
     * <p>The capacity can never exceed {@link SimdjsonConstants#SIMDJSON_MAXSIZE_BYTES}
     * and a {@link ErrorCode#CAPACITY} error is returned if it is attempted. Generally
     * used for reallocation. The parser reuses its buffers when the requested capacity
     * shrinks instead of reallocating.
     *
     * @param newCapacity the new capacity
     * @return {@link ErrorCode#SUCCESS} if there was no error, otherwise the error code
     */
    public ErrorCode setCapacity(long newCapacity) {
        if (newCapacity > SimdjsonConstants.SIMDJSON_MAXSIZE_BYTES) {
            return ErrorCode.CAPACITY;
        }
        // Stage 1 index output.
        long rounded = roundUpToMultipleOf64(newCapacity);
        if (rounded + 9 < rounded) {
            return ErrorCode.CAPACITY; // overflow
        }
        long maxStructures = rounded + 9;
        // Defensive parity with the C++ guard (max_structures > SIZE_MAX / sizeof(uint32_t)):
        // the structural index array is addressed by a 32-bit int here, so an overflowing count
        // must be rejected rather than silently clamped.
        if (maxStructures > Integer.MAX_VALUE) {
            return ErrorCode.CAPACITY;
        }
        try {
            // +1 so index 0 ("start of document") always has a slot.
            MemorySegment structural = allocateStructuralIndexes(maxStructures);
            setStructuralIndexes(structural);
            structural.set(ValueLayout.JAVA_INT, 0, 0);
            setNStructuralIndexes(0);
        } catch (OutOfMemoryError e) {
            setCapacityValue(0);
            return ErrorCode.MEMALLOC;
        }
        setBuf(null);
        setLen(0);
        setCapacityValue(newCapacity);
        return ErrorCode.SUCCESS;
    }

    /**
     * Change the max depth of this parser.
     *
     * <p>The max depth can never exceed {@link SimdjsonConstants#SIMDJSON_MAX_DEPTH} and
     * a {@link ErrorCode#CAPACITY} error is returned if it is attempted. Generally used
     * for reallocation.
     *
     * @param newMaxDepth the new max depth
     * @return {@link ErrorCode#SUCCESS} if there was no error, otherwise the error code
     */
    public ErrorCode setMaxDepth(long newMaxDepth) {
        // Single validation gate, port of the first clause of generic
        // dom_parser_implementation::set_max_depth:
        // `max_depth == 0 || max_depth > SIMDJSON_MAX_DEPTH` returns CAPACITY before any
        // allocation (the SIZE_MAX / sizeof(open_container) clause is dominated by
        // SIMDJSON_MAX_DEPTH here). Widen `== 0` to `<= 0`: this parameter is a signed
        // long, so unlike a C++ size_t caller a Java one can express negatives, which
        // would otherwise reach the arena below with a negative byte size. A depth of 0
        // or less would also let stage 2 write to element zero of an empty stack (heap
        // OOB), so it is refused here, at the same place upstream refuses it.
        if (newMaxDepth <= 0 || newMaxDepth > SimdjsonConstants.SIMDJSON_MAX_DEPTH) {
            return ErrorCode.CAPACITY;
        }
        try {
            setOpenContainers(allocateNative(newMaxDepth * OpenContainer.BYTE_SIZE));
        } catch (OutOfMemoryError e) {
            // Commit only on success, as generic set_max_depth does: a failed
            // stack allocation must leave the previous stacks and depth intact. The pre-fix
            // C++ dropped the old stacks and zeroed _max_depth, leaving a parser whose depth
            // did not match its (freed) stacks, which crashed stage 2; this port kept the
            // stacks but zeroed the depth, the mirror-image mismatch. Neither commit belongs
            // in the failure path: return MEMALLOC with the parser exactly as it was, ready
            // for a smaller depth request.
            return ErrorCode.MEMALLOC;
        }
        setMaxDepthValue(newMaxDepth);
        return ErrorCode.SUCCESS;
    }

    /**
     * Ensure this parser has enough memory to process JSON documents up to
     * {@code requestedCapacity} bytes in length and {@code requestedMaxDepth} depth.
     *
     * <p>Port of {@code dom_parser_implementation::allocate}: it only reallocates when
     * the requested {@code maxDepth} or {@code capacity} actually differs from the
     * current one, so shrinking capacity reuses existing parser buffers instead of
     * reallocating. A depth the single gate in {@link #setMaxDepth(long)} can never
     * honour — non-positive, or above {@link SimdjsonConstants#SIMDJSON_MAX_DEPTH} — is
     * rejected with {@link ErrorCode#CAPACITY} here as well, mirroring the unconditional
     * {@code set_max_depth()} call in {@code create_dom_parser_implementation}: unlike C++, a
     * fresh backend reports {@code maxDepth() == 0},
     * so without this check an explicitly requested zero would equal the current depth,
     * take the realloc shortcut around setMaxDepth, and "succeed" while leaving stage 2
     * without its open-containers stack. The old port papered over that by silently
     * substituting {@link SimdjsonConstants#DEFAULT_MAX_DEPTH}; upstream rejects the
     * request instead, and so does this port.
     *
     * @param requestedCapacity the new capacity
     * @param requestedMaxDepth the new max depth; must satisfy the {@link #setMaxDepth(long)}
     *        bounds ({@code 1 .. SIMDJSON_MAX_DEPTH}), there is no default substitution
     * @return {@link ErrorCode#SUCCESS} if there was no error, otherwise the error code
     */
    public ErrorCode allocate(long requestedCapacity, long requestedMaxDepth) {
        // Same validation as the single setMaxDepth gate, checked before the
        // equals-current shortcut below can hide an impossible request (see javadoc).
        if (requestedMaxDepth <= 0 || requestedMaxDepth > SimdjsonConstants.SIMDJSON_MAX_DEPTH) {
            return ErrorCode.CAPACITY;
        }
        if (this.maxDepth != requestedMaxDepth) {
            ErrorCode err = setMaxDepth(requestedMaxDepth);
            if (err != ErrorCode.SUCCESS) {
                return err;
            }
        }
        if (this.capacity != requestedCapacity) {
            ErrorCode err = setCapacity(requestedCapacity);
            if (err != ErrorCode.SUCCESS) {
                return err;
            }
        }
        return ErrorCode.SUCCESS;
    }

    /** The buffer of structural indices passed from stage 1 to stage 2 (a segment of
     *  {@code uint32_t}). May be {@code null} until {@link #setCapacity(long)} allocates it.
     *
     * @return the structural indexes segment
     */
    public MemorySegment structuralIndexes() {
        return structuralIndexes;
    }

    /** The array of open containers (a contiguous segment of 8-byte {@code open_container}
     *  values). May be {@code null} until {@link #setMaxDepth(long)} allocates it.
     *
     * @return the open-containers segment
     */
    public MemorySegment openContainers() {
        return openContainers;
    }

    /** The buffer passed to stage 1. */
    public MemorySegment buf() {
        return buf;
    }

    /** The length passed to stage 1. */
    public long len() {
        return len;
    }

    /** The document passed to stage 2. */
    public Document doc() {
        return doc;
    }

    /** Set the document for stage 2. */
    public void setDoc(Document doc) {
        this.doc = doc;
    }

    /** Set the stage 1 input buffer. */
    public void setBuf(MemorySegment buf) {
        this.buf = buf;
    }

    /** Set the stage 1 input length. */
    public void setLen(long len) {
        this.len = len;
    }

    /** The number of structural indices passed from stage 1 to stage 2. */
    public int nStructuralIndexes() {
        return nStructuralIndexes;
    }

    /** Set the number of structural indices passed from stage 1 to stage 2. */
    public void setNStructuralIndexes(int n) {
        this.nStructuralIndexes = n;
    }

    /** The next structural index to parse. */
    public int nextStructuralIndex() {
        return nextStructuralIndex;
    }

    /** Set the next structural index to parse. */
    public void setNextStructuralIndex(int n) {
        this.nextStructuralIndex = n;
    }

    private void setOpenContainers(MemorySegment openContainers) {
        this.openContainers = openContainers;
    }

    /** Whether big integers are stored as strings instead of {@code BIGINT_ERROR}. */
    public boolean numberAsString() {
        return numberAsString;
    }

    /** Set whether big integers are stored as strings instead of {@code BIGINT_ERROR}. */
    public void setNumberAsString(boolean numberAsString) {
        this.numberAsString = numberAsString;
    }

    /** Whether the input passed to {@link #parse} is not padded to {@code len + SIMDJSON_PADDING}. */
    public boolean unpadded() {
        return unpadded;
    }

    /** Set whether the input passed to {@link #parse} is not padded to {@code len + SIMDJSON_PADDING}. */
    public void setUnpadded(boolean unpadded) {
        this.unpadded = unpadded;
    }

    private void setStructuralIndexes(MemorySegment structuralIndexes) {
        this.structuralIndexes = structuralIndexes;
    }

    /**
     * Allocate a native segment owned by this parser's arena, sized for {@code n}
     * {@code int} ({@code uint32_t}) elements and zero-filled. Mirrors allocating
     * {@code structural_indexes} in C++.
     *
     * @param n the number of {@code uint32_t} elements
     * @return a native, zero-filled segment of {@code n * 4} bytes
     */
    private MemorySegment allocateStructuralIndexes(long n) {
        return ensureArena().allocate(n * 4);
    }

    /**
     * Allocate a zero-initialized native segment owned by this parser's arena.
     *
     * @param byteSize the size in bytes
     * @return a native, zero-filled segment of {@code byteSize} bytes
     */
    private MemorySegment allocateNative(long byteSize) {
        return ensureArena().allocate(byteSize);
    }

    /**
     * Lazily create the parser's arena on first use, guarding against double closes.
     *
     * @return the parser's arena, creating it if necessary
     */
    private Arena ensureArena() {
        if (arena == null) {
            arena = Arena.ofConfined();
        }
        return arena;
    }

    /**
     * Release this parser's native buffers. Mirrors the C++ destructor freeing the
     * {@code std::unique_ptr<>[]} buffers. After closing, the parser cannot be reused.
     *
     * <p>Idempotent: calling {@code close()} more than once is safe and releases no
     * further memory.
     */
    @Override
    public void close() {
        Arena current = this.arena;
        if (current != null) {
            current.close();
            this.arena = null;
        }
    }

    private static long roundUpToMultipleOf64(long value) {
        long mask = 63L;
        return (value + mask) & ~mask;
    }
}