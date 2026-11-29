package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.PaddedInput;
import org.simdjson.PaddedStringView;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * An on-demand JSON fragment iterator.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::parser}
 * ({@code generic/ondemand/parser.h}, {@code parser-inl.h}). It holds the stage-1 output
 * (through a {@link DomParserImpl}) and the string buffer used for lazy string unescaping.
 * {@link #iterate} runs stage 1 and returns an {@link OnDemandDocument} that parses
 * incrementally as the user accesses values.
 *
 * <p><b>Buffer lifetime.</b> Because parsing is done while iterating, the JSON buffer
 * must outlive the document iteration. Only one iteration may happen at a time per parser,
 * and the parser must be kept alive during iteration.
 */
public final class OnDemandParser implements AutoCloseable {

    /** The maximum capacity this parser is allowed to allocate. */
    private final long maxCapacity;

    /** The maximum depth (used only when {@code SIMDJSON_DEVELOPMENT_CHECKS} is on). */
    private long maxDepth;

    /** The underlying backend parser (owns structural indexes, buffers, and stage-1). */
    private DomParserImpl implementation;

    /** The current capacity (largest document this parser can process). */
    private long capacity;

    /** The length of the document being iterated. */
    private long documentLen;

    /** The string buffer for lazy unescaping. Owned by this parser. */
    private MemorySegment stringBuf;

    /** Owning arena for the string buffer. */
    private Arena arena;

    /**
     * Retained owning input for the byte[]/String convenience overloads, so the padded copy
     * backing the current document stays alive for its lifetime (released on the next iterate
     * or close).
     */
    private PaddedInput retainedInput;

    /**
     * Create a JSON parser.
     *
     * @param maxCapacity the maximum document length the parser can automatically handle
     */
    public OnDemandParser(long maxCapacity) {
        this.maxCapacity = maxCapacity;
        this.maxDepth = SimdjsonConstants.DEFAULT_MAX_DEPTH;
    }

    /**
     * Create a JSON parser with the default maximum capacity
     * ({@link SimdjsonConstants#SIMDJSON_MAXSIZE_BYTES}).
     */
    public OnDemandParser() {
        this(SimdjsonConstants.SIMDJSON_MAXSIZE_BYTES);
    }

    /**
     * The capacity of this parser (the largest document it can process).
     *
     * @return the current capacity in bytes
     */
    public long capacity() {
        return capacity;
    }

    /**
     * The maximum capacity of this parser (the largest document it is allowed to process).
     *
     * @return the maximum capacity in bytes
     */
    public long maxCapacity() {
        return maxCapacity;
    }

    /**
     * The maximum depth of this parser.
     *
     * @return the max depth
     */
    public long maxDepth() {
        return maxDepth;
    }

    /**
     * Ensure this parser has enough memory to process JSON documents up to {@code newCapacity}
     * bytes in length and {@code newMaxDepth} depth.
     *
     * @param newCapacity the new capacity
     * @param newMaxDepth the new max depth
     * @return {@link ErrorCode#SUCCESS} if there was no error
     */
    public ErrorCode allocate(long newCapacity, long newMaxDepth) {
        if (newCapacity > maxCapacity()) {
            return ErrorCode.CAPACITY;
        }
        if (stringBuf != null && newCapacity <= capacity() && newMaxDepth <= maxDepth()) {
            return ErrorCode.SUCCESS;
        }

        // string_capacity copied from document::allocate.
        capacity = 0;
        if (5 * (newCapacity / 3) + SimdjsonConstants.SIMDJSON_PADDING < SimdjsonConstants.SIMDJSON_PADDING) {
            return ErrorCode.CAPACITY; // overflow
        }
        long stringCapacity = roundUpToMultipleOf64(5 * (newCapacity / 3) + SimdjsonConstants.SIMDJSON_PADDING);
        try {
            ensureArena();
            stringBuf = arena.allocate(stringCapacity);
        } catch (OutOfMemoryError e) {
            capacity = 0;
            return ErrorCode.MEMALLOC;
        }
        if (implementation == null) {
            implementation = new DomParserImpl();
        }
        ErrorCode err = implementation.setCapacity(newCapacity);
        if (err != ErrorCode.SUCCESS) {
            return err;
        }
        err = implementation.setMaxDepth(newMaxDepth);
        if (err != ErrorCode.SUCCESS) {
            return err;
        }
        this.capacity = newCapacity;
        this.maxDepth = newMaxDepth;
        return ErrorCode.SUCCESS;
    }

    private Arena ensureArena() {
        if (arena == null) {
            arena = Arena.ofConfined();
        }
        return arena;
    }

    /**
     * Start iterating an on-demand JSON document from a {@link PaddedStringView}.
     *
     * @param json the (padded) JSON document
     * @return the document
     * @throws SimdjsonError if there is insufficient padding or a stage-1 error occurs
     */
    public OnDemandDocument iterate(PaddedStringView json) {
        Objects.requireNonNull(json, "json");
        if (!json.hasSufficientPadding()) {
            throw new SimdjsonError(ErrorCode.INSUFFICIENT_PADDING);
        }
        // Mirrors iterate(padded_string_view) in generic/ondemand/parser-inl.h: when the
        // only padding this view has is trailing white space, take it out of the document
        // so neither stage reads past the view's capacity.
        json.useTrailingWhitespaceAsPadding();
        json.removeUtf8Bom();
        documentLen = json.length();

        if (capacity() < json.length() || stringBuf == null) {
            ErrorCode err = allocate(json.length(), maxDepth());
            if (err != ErrorCode.SUCCESS) {
                throw new SimdjsonError(err);
            }
        }
        // Run stage 1. The segment starting at the content must remain readable for
        // len + SIMDJSON_PADDING (stage 1 and on-demand both read the padding), so pass the
        // view from its origin across its whole padded capacity rather than just `len`.
        MemorySegment data = json.data().asSlice(json.origin(), json.capacity() - json.origin());
        ErrorCode err = implementation.stage1(data, json.length(), Stage1Mode.REGULAR);
        if (err != ErrorCode.SUCCESS) {
            throw new SimdjsonError(err);
        }
        JsonIterator iter = new JsonIterator(data, this);
        return OnDemandDocument.start(iter);
    }

    /**
     * Start iterating an on-demand JSON document from a {@code byte[]}.
     * The array is wrapped into a padded input (copied if needed). The padded copy (if any)
     * is retained by this parser so the document stays valid until the next {@code iterate}
     * or {@link #close()}.
     *
     * @param json the JSON document bytes
     * @return the document
     * @throws SimdjsonError if there is a stage-1 error
     */
    public OnDemandDocument iterate(byte[] json) {
        Objects.requireNonNull(json, "json");
        releaseRetainedInput();
        PaddedInput input = PaddedInput.of(json);
        retainedInput = input;
        return iterate(input.asView());
    }

    /**
     * Start iterating an on-demand JSON document from a {@link String}.
     *
     * @param json the JSON document
     * @return the document
     * @throws SimdjsonError if there is a stage-1 error
     */
    public OnDemandDocument iterate(String json) {
        Objects.requireNonNull(json, "json");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        return iterate(bytes);
    }

    private void releaseRetainedInput() {
        if (retainedInput != null) {
            retainedInput.close();
            retainedInput = null;
        }
    }

    // ------------------------------------------------------------------
    // iterate_many (document stream)
    // ------------------------------------------------------------------

    /**
     * Start iterating over multiple JSON documents in a single buffer (batched NDJSON and related
     * stream parsing).
     *
     * <p>Port of {@code ondemand::parser::iterate_many}. The buffer is subdivided into
     * {@code batchSize}-byte windows and parsed incrementally. The returned stream owns no input:
     * the {@code byte[]} is copied into a retained padded buffer that stays alive until the next
     * {@code iterate}/{@code iterateMany} or {@link #close()}.
     *
     * @param buf       the concatenated JSON documents
     * @param batchSize the window size (raised to at least
     *        {@link SimdjsonConstants#MINIMAL_BATCH_SIZE})
     * @param format    the stream format
     * @return a forward-only stream of documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public OnDemandDocumentStream iterateMany(byte[] buf, long batchSize, StreamFormat format) {
        Objects.requireNonNull(buf, "buf");
        releaseRetainedInput();
        PaddedInput input = PaddedInput.of(buf);
        retainedInput = input;
        return iterateManyInternal(input.asView(), batchSize, format);
    }

    /**
     * Start iterating over multiple JSON documents in a single buffer with the default batch size
     * and the whitespace-delimited (NDJSON) format.
     *
     * @param buf the concatenated JSON documents
     * @return a forward-only stream of documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public OnDemandDocumentStream iterateMany(byte[] buf) {
        return iterateMany(buf, SimdjsonConstants.DEFAULT_BATCH_SIZE, StreamFormat.WHITESPACE_DELIMITED);
    }

    /**
     * Start iterating over multiple JSON documents in a single buffer with the whitespace-delimited
     * (NDJSON) format.
     *
     * @param buf       the concatenated JSON documents
     * @param batchSize the window size
     * @return a forward-only stream of documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public OnDemandDocumentStream iterateMany(byte[] buf, long batchSize) {
        return iterateMany(buf, batchSize, StreamFormat.WHITESPACE_DELIMITED);
    }

    /**
     * Start iterating over multiple JSON documents in a {@link String} with the default batch size
     * and the whitespace-delimited (NDJSON) format.
     *
     * @param json the concatenated JSON documents
     * @return a forward-only stream of documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public OnDemandDocumentStream iterateMany(String json) {
        Objects.requireNonNull(json, "json");
        return iterateMany(json.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Start iterating over multiple JSON documents in a single {@link PaddedStringView}. The view
     * is borrowed (not retained): it must outlive iteration.
     *
     * @param json      the (padded) concatenated JSON documents
     * @param batchSize the window size
     * @param format    the stream format
     * @return a forward-only stream of documents
     * @throws SimdjsonError if there is insufficient padding or the stream cannot be created
     */
    public OnDemandDocumentStream iterateMany(PaddedStringView json, long batchSize, StreamFormat format) {
        Objects.requireNonNull(json, "json");
        return iterateManyInternal(json, batchSize, format);
    }

    /**
     * Internal stream construction. For {@link StreamFormat#COMMA_DELIMITED_ARRAY}, strips the
     * outer array brackets by advancing a zero-copy view over the same buffer (which is never
     * mutated).
     */
    private OnDemandDocumentStream iterateManyInternal(PaddedStringView json, long batchSize,
                                                       StreamFormat format) {
        if (!json.hasSufficientPadding()) {
            throw new SimdjsonError(ErrorCode.INSUFFICIENT_PADDING);
        }
        // Mirrors iterate_many(padded_string_view, ...) in generic/ondemand/parser-inl.h:
        // white-space-as-padding must not be read as document content.
        json.useTrailingWhitespaceAsPadding();
        json.removeUtf8Bom();
        long size = batchSize;
        if (format == StreamFormat.COMMA_DELIMITED_ARRAY) {
            PaddedStringView stripped = json.stripOuterArray();
            MemorySegment data = stripped.data().asSlice(stripped.origin(), stripped.capacity() - stripped.origin());
            return new OnDemandDocumentStream(this, data, stripped.length(), size, StreamFormat.COMMA_DELIMITED);
        }
        documentLen = json.length();
        // The whole padded buffer, readable across its full padded capacity, is passed to stage 1.
        MemorySegment data = json.data().asSlice(json.origin(), json.capacity() - json.origin());
        return new OnDemandDocumentStream(this, data, json.length(), size, format);
    }

    /**
     * Unescape a JSON string to the string buffer, replacing escape sequences, and advance the
     * shared string-buffer cursor (each unescape reserves its own region of the buffer).
     *
     * @param in the raw JSON string (points just after the opening quote)
     * @param iter the iterator whose string-buffer cursor is advanced
     * @param allowReplacement whether to allow replacement of invalid surrogate pairs
     * @return the unescaped string
     * @throws SimdjsonError if parsing the string fails ({@link ErrorCode#STRING_ERROR})
     */
    String unescape(RawJsonString in, JsonIterator iter, boolean allowReplacement) {
        long dst = iter.stringBufLoc();
        int end = implementation.parseString(in.buf(), in.offset(), stringBuf, dst, allowReplacement);
        if (end < 0) {
            throw new SimdjsonError(ErrorCode.STRING_ERROR);
        }
        iter.setStringBufLoc(end);
        byte[] bytes = new byte[end - (int) dst];
        MemorySegment.copy(stringBuf, ValueLayout.JAVA_BYTE, dst, bytes, 0, bytes.length);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** The current document length. */
    long documentLen() {
        return documentLen;
    }

    /** The string buffer for lazy unescaping. */
    MemorySegment stringBuf() {
        return stringBuf;
    }

    /** The underlying backend parser. */
    DomParserImpl implementation() {
        return implementation;
    }

    /** Round a byte count up to a multiple of 64. */
    private static long roundUpToMultipleOf64(long value) {
        long mask = 63L;
        return (value + mask) & ~mask;
    }

    @Override
    public void close() {
        releaseRetainedInput();
        if (implementation != null) {
            implementation.close();
            implementation = null;
        }
        if (arena != null) {
            arena.close();
            arena = null;
        }
        stringBuf = null;
        capacity = 0;
    }
}
