package org.simdjson.dom;

import org.simdjson.ErrorCode;
import org.simdjson.PaddedInput;
import org.simdjson.PaddedStringView;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.TapeRef;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * A persistent, reusable DOM parser.
 *
 * <p>1:1 port of the C++ {@code simdjson::dom::parser} ({@code dom/parser.h},
 * {@code parser-inl.h}). A high-level parser that combines stage 1 (#5) and stage 2 (#7)
 * into a single {@link #parse} entry point, returning a {@link DomElement}
 * pointing at the root of the parsed document.
 *
 * <p>The parser holds the buffers necessary for parsing as well as one internal
 * {@link Document}: each {@code parse} call overwrites the previous document, so the
 * returned elements remain valid only until the next parse (or the parser is closed). Use
 * {@link #parseIntoDocument(Document, byte[], int, boolean)} to parse into a caller-owned
 * document that outlives the parser.
 *
 * <p>This class is not thread safe: one parser cannot produce two documents at the same time.
 */
public final class DomParser implements AutoCloseable {

    /** The largest document this parser will automatically support. */
    private long maxDocumentCapacity;

    /** Whether to store big integers as strings instead of returning {@link ErrorCode#BIGINT_ERROR}. */
    private boolean numberAsString;

    /** The underlying backend parser, created lazily on first allocation. */
    private DomParserImpl implementation;

    /** The parser-owned document, overwritten on each parse. */
    private final Document doc = new Document();

    /**
     * The loaded (copied) padded buffer, reused across parses that request padding.
     *
     * <p>Backed by a heap {@code byte[]} ({@link MemorySegment#ofArray}) rather than an
     * arena-allocated segment: the stage-2 walk does a guarded byte read per token, and
     * those are markedly cheaper against a heap segment, so parsing a document copied for padding
     * is several percent faster. The buffer is only ever handed to the SIMD/tape code as a
     * {@link MemorySegment}, so the backing kind is an implementation detail; the zero padding
     * (which the vector/scalar tail reads rely on) comes from the zero-initialized array.
     */
    private MemorySegment loadedBytes;

    /** Capacity of the {@code loadedBytes} buffer. */
    private long loadedBytesCapacity;

    /**
     * Create a JSON parser.
     *
     * @param maxCapacity the maximum document length the parser can automatically handle,
     *        up to {@link SimdjsonConstants#SIMDJSON_MAXSIZE_BYTES}; defaults to
     *        {@link SimdjsonConstants#SIMDJSON_MAXSIZE_BYTES}
     */
    public DomParser(long maxCapacity) {
        this.maxDocumentCapacity = maxCapacity;
    }

    /**
     * Create a JSON parser with the default maximum capacity
     * ({@link SimdjsonConstants#SIMDJSON_MAXSIZE_BYTES}).
     */
    public DomParser() {
        this(SimdjsonConstants.SIMDJSON_MAXSIZE_BYTES);
    }

    /**
     * The largest document this parser can support without reallocating.
     *
     * @return the current capacity in bytes
     */
    public long capacity() {
        return implementation == null ? 0 : implementation.capacity();
    }

    /**
     * The largest document this parser can automatically support (it reallocates as needed
     * up to this amount).
     *
     * @return the maximum capacity in bytes
     */
    public long maxCapacity() {
        return maxDocumentCapacity;
    }

    /**
     * The maximum level of nested objects and arrays supported by this parser.
     *
     * @return the maximum depth
     */
    public long maxDepth() {
        return implementation == null ? SimdjsonConstants.DEFAULT_MAX_DEPTH : implementation.maxDepth();
    }

    /**
     * Set the maximum capacity this parser will automatically allocate up to. Values below
     * {@link SimdjsonConstants#MINIMAL_DOCUMENT_CAPACITY} are raised to that constant.
     *
     * @param maxBytes the new maximum capacity in bytes
     */
    public void setMaxCapacity(long maxBytes) {
        maxDocumentCapacity = Math.max(maxBytes, SimdjsonConstants.MINIMAL_DOCUMENT_CAPACITY);
    }

    /**
     * Enable or disable storing big integers (exceeding the 64-bit range) as strings in the
     * tape instead of returning {@link ErrorCode#BIGINT_ERROR}.
     *
     * @param enabled whether to store big integers as strings
     */
    public void numberAsString(boolean enabled) {
        this.numberAsString = enabled;
    }

    /**
     * Whether big integers are stored as strings in the tape.
     *
     * @return the {@code number_as_string} flag
     */
    public boolean numberAsString() {
        return numberAsString;
    }

    /**
     * Parse a JSON document from a {@code byte[]} and return its root element.
     *
     * <p>The buffer must be padded to at least
     * {@link SimdjsonConstants#SIMDJSON_PADDING} bytes past the content; if it is not, the
     * content is copied into a padded buffer before parsing.
     *
     * @param buf the UTF-8 JSON bytes
     * @param len the length of the JSON content
     * @return the root {@link DomElement}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parse(byte[] buf, int len) {
        Objects.requireNonNull(buf, "buf");
        return parse(buf, 0, len, true);
    }

    /**
     * Parse a JSON document from a {@code byte[]} and return its root element.
     *
     * @param buf the UTF-8 JSON bytes
     * @return the root {@link DomElement}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parse(byte[] buf) {
        return parse(buf, buf.length);
    }

    /**
     * Parse a JSON document from a {@link String}.
     *
     * @param json the JSON document
     * @return the root {@link DomElement}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parse(String json) {
        Objects.requireNonNull(json, "json");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        return parse(bytes, bytes.length);
    }

    /**
     * Parse a JSON document from a portion of a {@code byte[]} and return its root element.
     *
     * @param buf the UTF-8 JSON bytes
     * @param offset the start of the JSON content within {@code buf}
     * @param len the length of the JSON content
     * @param reallocIfNeeded whether to copy into a padded buffer when {@code buf} is not
     *        already padded (if {@code false}, {@code buf} must have at least
     *        {@link SimdjsonConstants#SIMDJSON_PADDING} spare bytes beyond {@code offset + len})
     * @return the root {@link DomElement}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parse(byte[] buf, int offset, int len, boolean reallocIfNeeded) {
        Objects.requireNonNull(buf, "buf");
        if (offset < 0 || len < 0 || offset > buf.length - len) {
            throw new IndexOutOfBoundsException("range [" + offset + ", " + (offset + len)
                    + ") out of bounds for byte[" + buf.length + "]");
        }
        MemorySegment segment = MemorySegment.ofArray(buf);
        return parseSegment(segment, offset, len, reallocIfNeeded);
    }

    /**
     * Parse a JSON document from a {@link PaddedInput} and return its root element.
     *
     * @param input the padded input
     * @return the root {@link DomElement}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parse(PaddedInput input) {
        Objects.requireNonNull(input, "input");
        PaddedStringView view = input.asView();
        return parseSegmentIntoTarget(doc, view.data(), view.origin(), view.length(), false);
    }

    /**
     * Parse into a caller-provided document and return its root element.
     *
     * <p>Port of {@code parser::parse_into_document}. After this call the parser is no
     * longer needed; the parsed data lives in {@code target} and stays valid as long as
     * {@code target} does.
     *
     * @param target the document to parse into
     * @param buf the UTF-8 JSON bytes
     * @param len the length of the JSON content
     * @param reallocIfNeeded whether to copy into a padded buffer when needed
     * @return the root {@link DomElement} of {@code target}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parseIntoDocument(Document target, byte[] buf, int len, boolean reallocIfNeeded) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(buf, "buf");
        return parseSegmentIntoTarget(target, MemorySegment.ofArray(buf), 0, len, reallocIfNeeded);
    }

    /**
     * Parse into a {@link Document} and return its root element.
     *
     * @param target the document to parse into
     * @param json the JSON document
     * @return the root {@link DomElement}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parseIntoDocument(Document target, String json) {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        return parseIntoDocument(target, bytes, bytes.length, true);
    }

    private DomElement parseSegment(MemorySegment segment, int offset, int len, boolean reallocIfNeeded) {
        return parseSegmentIntoTarget(doc, segment, offset, len, reallocIfNeeded);
    }

    /**
     * Parse a JSON document from a buffer that is <em>not</em> padded, without copying it, and
     * return its root element.
     *
     * <p>Port of {@code parser::parse_unpadded}. Like
     * {@link #parse(byte[], int, int, boolean) parse(buf, offset, len, false)} it parses in place
     * (no padded copy), but it also tells the implementation that the buffer is <em>not</em>
     * padded so stage 2 avoids reading past {@code offset + len} (bounded string unescaping,
     * padded copies for near-the-end numbers, length-aware atoms). The caller must only guarantee
     * {@code len} readable bytes at {@code offset}; stage 1 reads are already bounded by the
     * block reader.
     *
     * @param buf the UTF-8 JSON bytes
     * @param offset the start of the JSON content within {@code buf}
     * @param len the length of the JSON content
     * @return the root {@link DomElement}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parseUnpadded(byte[] buf, int offset, int len) {
        Objects.requireNonNull(buf, "buf");
        if (offset < 0 || len < 0 || offset > buf.length - len) {
            throw new IndexOutOfBoundsException("range [" + offset + ", " + (offset + len)
                    + ") out of bounds for byte[" + buf.length + "]");
        }
        return parseSegmentIntoTarget(doc, MemorySegment.ofArray(buf), offset, len, false, true);
    }

    /**
     * Parse a JSON document that is <em>not</em> padded, without copying it, and return its root
     * element. See {@link #parseUnpadded(byte[], int, int)}.
     *
     * @param buf the UTF-8 JSON bytes (used in full, no padding assumed)
     * @return the root {@link DomElement}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parseUnpadded(byte[] buf) {
        Objects.requireNonNull(buf, "buf");
        return parseUnpadded(buf, 0, buf.length);
    }

    /**
     * Parse into a caller-provided document from a buffer that is <em>not</em> padded, without
     * copying it. Port of {@code parser::parse_into_document_unpadded}.
     *
     * @param target the document to parse into
     * @param buf the UTF-8 JSON bytes
     * @param offset the start of the JSON content within {@code buf}
     * @param len the length of the JSON content
     * @return the root {@link DomElement} of {@code target}
     * @throws SimdjsonError if the document cannot be parsed
     */
    public DomElement parseIntoDocumentUnpadded(Document target, byte[] buf, int offset, int len) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(buf, "buf");
        if (offset < 0 || len < 0 || offset > buf.length - len) {
            throw new IndexOutOfBoundsException("range [" + offset + ", " + (offset + len)
                    + ") out of bounds for byte[" + buf.length + "]");
        }
        return parseSegmentIntoTarget(target, MemorySegment.ofArray(buf), offset, len, false, true);
    }

    private DomElement parseSegmentIntoTarget(Document target, MemorySegment segment,
                                              int offset, int len, boolean reallocIfNeeded) {
        return parseSegmentIntoTarget(target, segment, offset, len, reallocIfNeeded, false);
    }

    private DomElement parseSegmentIntoTarget(Document target, MemorySegment segment,
                                              int offset, int len, boolean reallocIfNeeded,
                                              boolean unpadded) {
        ErrorCode err = ensureCapacity(target, len);
        if (err != ErrorCode.SUCCESS) {
            throw new SimdjsonError(err);
        }
        if (reallocIfNeeded) {
            // Make sure we have enough capacity to copy len bytes.
            if (loadedBytes == null || loadedBytesCapacity < len) {
                // Heap-backed padded buffer (see loadedBytes); zero-initialized array supplies the
                // SIMDJSON_PADDING zero tail the scanners read past len.
                long total;
                try {
                    total = Math.addExact(len, SimdjsonConstants.SIMDJSON_PADDING);
                } catch (ArithmeticException overflow) {
                    throw new SimdjsonError(ErrorCode.CAPACITY);
                }
                if (total > Integer.MAX_VALUE - 8) {
                    throw new SimdjsonError(ErrorCode.CAPACITY);
                }
                loadedBytes = MemorySegment.ofArray(new byte[(int) total]);
                loadedBytesCapacity = len;
            }
            MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, offset, loadedBytes, ValueLayout.JAVA_BYTE, 0, len);
            segment = loadedBytes;
            offset = 0;
        }

        MemorySegment utf8Check = segment.asSlice(offset, len);
        if (hasUtf8Bom(utf8Check)) {
            offset += 3;
            len -= 3;
        }

        implementation.setNumberAsString(numberAsString);
        // Mirror parser-inl.h: tell the implementation the buffer is unpadded for this parse,
        // then restore so a later padded parse uses the fast path.
        implementation.setUnpadded(unpadded);
        try {
            err = implementation.parse(segment.asSlice(offset), len, target);
        } finally {
            implementation.setUnpadded(false);
        }
        if (err != ErrorCode.SUCCESS) {
            throw new SimdjsonError(err);
        }
        return rootElement(target);
    }

    /**
     * The root element of {@code target}: tape index 1 (the document root slot, after the
     * tape-0 sentinel), port of {@code document::root()}.
     */
    private static DomElement rootElement(Document target) {
        return new DomElement(new TapeRef(target, 1));
    }

    private boolean hasUtf8Bom(MemorySegment s) {
        return s.byteSize() >= 3
                && s.get(ValueLayout.JAVA_BYTE, 0) == (byte) 0xEF
                && s.get(ValueLayout.JAVA_BYTE, 1) == (byte) 0xBB
                && s.get(ValueLayout.JAVA_BYTE, 2) == (byte) 0xBF;
    }

    private ErrorCode ensureCapacity(Document target, long desiredCapacity) {
        long desired = Math.max(desiredCapacity, SimdjsonConstants.MINIMAL_DOCUMENT_CAPACITY);
        // Ensure the parser and the target document are both big enough.
        if (capacity() < desired || target.capacity() < desired) {
            if (desired > maxCapacity()) {
                return ErrorCode.CAPACITY;
            }
            ErrorCode err1 = target.capacity() < desired ? target.allocate(desired) : ErrorCode.SUCCESS;
            ErrorCode err2 = capacity() < desired ? allocate(desired, maxDepth()) : ErrorCode.SUCCESS;
            if (err1 != ErrorCode.SUCCESS) {
                return err1;
            }
            if (err2 != ErrorCode.SUCCESS) {
                return err2;
            }
        }
        return ErrorCode.SUCCESS;
    }

    /**
     * Allocate the parser buffers for at least {@code capacity} bytes and {@code maxDepth}
     * depth. Returns {@link ErrorCode#SUCCESS} on success.
     *
     * <p>Port of {@code simdjson::dom::parser::allocate} ({@code dom/parser-inl.h}). An
     * implementation that this call had to create and could not finish allocating is dropped,
     * so a failed call leaves the parser exactly as fresh: the next parse starts over at the
     * default depth instead of reusing a half-built backend that stage 2 would crash on.
     */
    public ErrorCode allocate(long capacity, long maxDepth) {
        // Hoisted dom_parser_implementation::set_max_depth validation — the full first
        // clause of the C++ check, `max_depth == 0 || max_depth > SIMDJSON_MAX_DEPTH`
        // (the SIZE_MAX / sizeof(open_container) clause is dominated by SIMDJSON_MAX_DEPTH
        // here), with `== 0` widened to `<= 0` because this parameter is a signed long
        // while C++ size_t callers cannot express negatives. An impossible depth returns
        // CAPACITY before any allocation or implementation creation, exactly like
        // upstream create_dom_parser_implementation calling set_max_depth unconditionally
        // (errortests.cpp failed_allocate_then_parse). Only an explicitly requested depth
        // reaches this check as 0 or less: unset depths arrive through maxDepth(), which
        // reports DEFAULT_MAX_DEPTH when no implementation exists, so default-constructed
        // parsers keep resolving an unset depth exactly as C++ does through its default
        // function parameter.
        if (maxDepth <= 0 || maxDepth > SimdjsonConstants.SIMDJSON_MAX_DEPTH) {
            return ErrorCode.CAPACITY;
        }
        boolean createdHere = implementation == null;
        if (createdHere) {
            implementation = new DomParserImpl();
        }
        ErrorCode err = implementation.allocate(capacity, maxDepth);
        if (err != ErrorCode.SUCCESS && createdHere) {
            // Port of `if (err) { implementation.reset(); }` in parser-inl.h allocate()
            // (errortests.cpp failed_allocate_then_parse): a fresh parser
            // must not keep a half-built implementation after a failed create — capacity and
            // stage-2 stacks could disagree, and the next parse would skip reallocation and
            // run stage 2 against an inconsistent backend. Dropping it restores the fresh
            // observations: capacity() -> 0 and maxDepth() -> DEFAULT_MAX_DEPTH through the
            // implementation == null ternaries above (exactly parser::capacity()/max_depth()).
            implementation.close();
            implementation = null;
        }
        return err;
    }

    /** The backend parser implementation (package-private, for {@link DomDocumentStream}). */
    DomParserImpl implementation() {
        return implementation;
    }

    /** The parser-owned document (package-private, for {@link DomDocumentStream}). */
    Document document() {
        return doc;
    }

    /**
     * Parse a stream of JSON documents from a {@code byte[]} and return a forward-only stream.
     *
     * <p>Port of {@code dom::parser::parse_many}. The buffer is subdivided into
     * {@code batchSize}-byte windows and parsed incrementally, producing one {@link DomElement}
     * per document in each batch.
     *
     * @param buf       the concatenated JSON documents
     * @param batchSize the window size
     * @param format    the stream format
     * @return a forward-only stream of DOM documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public DomDocumentStream parseMany(byte[] buf, long batchSize, StreamFormat format) {
        Objects.requireNonNull(buf, "buf");
        PaddedInput input = PaddedInput.of(buf);
        return parseMany(input.asView(), batchSize, format, input);
    }

    /**
     * Parse a stream of JSON documents from a {@code byte[]} with the default batch size and the
     * whitespace-delimited (NDJSON) format.
     *
     * @param buf the concatenated JSON documents
     * @return a forward-only stream of DOM documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public DomDocumentStream parseMany(byte[] buf) {
        return parseMany(buf, SimdjsonConstants.DEFAULT_BATCH_SIZE, StreamFormat.WHITESPACE_DELIMITED);
    }

    /**
     * Parse a stream of JSON documents from a {@code byte[]} with the whitespace-delimited
     * (NDJSON) format and the given window size.
     *
     * @param buf       the concatenated JSON documents
     * @param batchSize the window size
     * @return a forward-only stream of DOM documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public DomDocumentStream parseMany(byte[] buf, long batchSize) {
        return parseMany(buf, batchSize, StreamFormat.WHITESPACE_DELIMITED);
    }

    /**
     * Parse a stream of JSON documents from a {@link String} with the default batch size and the
     * whitespace-delimited (NDJSON) format.
     *
     * @param json the concatenated JSON documents
     * @return a forward-only stream of DOM documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public DomDocumentStream parseMany(String json) {
        Objects.requireNonNull(json, "json");
        return parseMany(json.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Parse a stream of JSON documents from a {@link PaddedStringView}. The view is borrowed (not
     * retained): it must outlive iteration.
     *
     * @param json      the (padded) concatenated JSON documents
     * @param batchSize the window size
     * @param format    the stream format
     * @return a forward-only stream of DOM documents
     * @throws SimdjsonError if the stream cannot be created
     */
    public DomDocumentStream parseMany(PaddedStringView json, long batchSize, StreamFormat format) {
        return parseMany(json, batchSize, format, null);
    }

    /**
     * Parse a stream of JSON documents from a {@link PaddedStringView}, optionally retaining a
     * caller-provided {@link PaddedInput} whose native buffer must outlive iteration.
     */
    private DomDocumentStream parseMany(PaddedStringView json, long batchSize, StreamFormat format,
                                        PaddedInput retained) {
        Objects.requireNonNull(json, "json");
        if (!json.hasSufficientPadding()) {
            throw new SimdjsonError(ErrorCode.INSUFFICIENT_PADDING);
        }
        // Mirrors parser-inl.h: a view whose padding is white space standing in
        // for the SIMDJSON_PADDING bytes past the content must be shortened
        // before parsing, so neither stage reads past the view's capacity.
        json.useTrailingWhitespaceAsPadding();
        json.removeUtf8Bom();
        long size = batchSize;
        if (format == StreamFormat.COMMA_DELIMITED_ARRAY) {
            PaddedStringView stripped = json.stripOuterArray();
            MemorySegment data = stripped.data().asSlice(stripped.origin(), stripped.capacity() - stripped.origin());
            return new DomDocumentStream(this, data, stripped.length(), (int) size, StreamFormat.COMMA_DELIMITED, retained);
        }
        MemorySegment data = json.data().asSlice(json.origin(), json.capacity() - json.origin());
        return new DomDocumentStream(this, data, json.length(), (int) size, format, retained);
    }

    /**
     * Release all resources held by this parser.
     */
    @Override
    public void close() {
        if (implementation != null) {
            implementation.close();
            implementation = null;
        }
        loadedBytes = null;
        loadedBytesCapacity = 0;
        doc.close();
    }
}