package org.simdjson.dom;

import org.simdjson.ErrorCode;
import org.simdjson.PaddedInput;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.internal.TapeRef;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * A forward-only stream of DOM JSON documents from a single buffer (batched NDJSON and related
 * stream parsing).
 *
 * <p>1:1 port of the C++ {@code simdjson::dom::document_stream}
 * ({@code dom/document_stream.h}, {@code document_stream-inl.h}). It subdivides the input into
 * {@code batchSize}-byte windows, runs stage 1 on each batch, and parses the contained documents
 * with stage 2, producing one {@link DomElement} per document.
 *
 * <p>The buffer must be padded to {@code len + SIMDJSON_PADDING}. Every returned element points
 * into the parser-owned document and is overwritten by the next document in the stream.
 *
 * <p>Streams created from a {@code byte[]} (via {@code DomParser.parseMany}) may own a padded
 * native copy of the input; {@link #close()} releases it. For streams created from a borrowed
 * {@link org.simdjson.PaddedStringView}, closing is a no-op.
 */
public final class DomDocumentStream implements Iterable<DomElement>, AutoCloseable {

    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;

    /** The parser used to run stage 1/2. */
    private final DomParser parser;

    /** The raw input buffer (absolute). */
    private final MemorySegment buf;

    /** The input length in bytes. */
    private final int len;

    /** The batch (window) size. */
    private final int batchSize;

    /** The stream format. */
    private final StreamFormat format;

    /** A retained padded input whose native buffer must outlive iteration (may be {@code null}). */
    private final PaddedInput retained;

    /** The error (or lack thereof) from the current batch/document. */
    private ErrorCode error = ErrorCode.SUCCESS;

    /** The offset of the start of the current batch (within {@code buf}). */
    private int batchStart;

    /** The absolute offset of the current document within {@code buf}. */
    private int docIndex;

    /**
     * Create a DOM document stream (package-private, constructed by {@link DomParser#parseMany}).
     */
    DomDocumentStream(DomParser parser, MemorySegment buf, int len, int batchSize, StreamFormat format,
                      PaddedInput retained) {
        this.parser = parser;
        this.buf = buf;
        this.len = len;
        this.batchSize = batchSize <= SimdjsonConstants.MINIMAL_BATCH_SIZE
                ? SimdjsonConstants.MINIMAL_BATCH_SIZE : batchSize;
        this.format = format;
        this.retained = retained;
    }

    private DomParserImpl impl() {
        return parser.implementation();
    }

    /**
     * The input size in bytes.
     *
     * @return the size in bytes
     */
    public int sizeInBytes() {
        return len;
    }

    /**
     * The number of bytes that were not parsed at the end of the stream. Only call this after
     * iterating through all documents.
     *
     * @return the number of unparsed bytes at the end of the stream, or zero when the
     *         input held no document bytes (empty input, {@code []} in
     *         comma-delimited-array form, BOM-only input)
     */
    public long truncatedBytes() {
        // Stage 1 returns EMPTY on zero-length input before writing the index
        // sentinels read below, so they would still hold a previous stream's values.
        if (len == 0) {
            return 0;
        }
        if (error == ErrorCode.CAPACITY) {
            return (long) len - batchStart;
        }
        int n = impl().nStructuralIndexes();
        return (int) impl().structuralIndexes().get(INT, (long) n * 4)
                - (int) impl().structuralIndexes().get(INT, ((long) n + 1) * 4);
    }

    /**
     * The current error from the stream, or {@link ErrorCode#SUCCESS} if there is none.
     *
     * @return the current error
     */
    public ErrorCode error() {
        return error;
    }

    /**
     * Whether the stream has been fully consumed (no more documents). Port of
     * {@code document_stream::iterator::at_end}.
     *
     * @return {@code true} after all documents have been iterated, or on error
     */
    public boolean atEnd() {
        return error == ErrorCode.EMPTY || (error != ErrorCode.SUCCESS);
    }

    /**
     * The byte offset (within the whole input buffer) at which the current document starts.
     *
     * <p>Port of {@code document_stream::iterator::current_index}. Requires that iteration has
     * begun (e.g. the first {@code next()} has been called); otherwise returns {@code 0}.
     *
     * @return the current document's start offset in bytes
     */
    public int currentIndex() {
        return docIndex;
    }

    /**
     * The raw source bytes of the current document, without any trailing whitespace, NUL, RS
     * (0x1E), or (for comma-delimited) root comma. It spans the whole current document:
     * {@code currentIndex() + source().length()} is the offset just past the end of the current
     * document, which is useful when reading a stream in chunks. On a stream in an error state it
     * returns the rest of the input.
     *
     * <p>Port of {@code document_stream::iterator::source}. Requires that iteration has begun.
     *
     * @return the current document's source text as a UTF-8 string
     */
    public String source() {
        int firstChar = buf.get(java.lang.foreign.ValueLayout.JAVA_BYTE, docIndex) & 0xff;
        boolean objectOrArray = firstChar == '[' || firstChar == '{';
        int nsiImpl = impl().nextStructuralIndex();
        if (objectOrArray) {
            int nextDoc = batchStart + (int) impl().structuralIndexes().get(INT, (long) (nsiImpl - 1) * 4);
            int len = nextDoc - currentIndex() + 1;
            return new String(buf.asSlice(docIndex, len).toArray(ValueLayout.JAVA_BYTE), java.nio.charset.StandardCharsets.UTF_8);
        } else {
            int nextDoc = batchStart + (int) impl().structuralIndexes().get(INT, (long) nsiImpl * 4);
            int svlen = nextDoc - currentIndex();
            byte[] bytes = buf.asSlice(docIndex, Math.max(0, svlen)).toArray(ValueLayout.JAVA_BYTE);
            // When the scalar is followed by a truncated document, the structural
            // indexes of that document were dropped and next_doc_index is the end of
            // the input, so we bound the scalar by scanning the token itself.
            if (svlen > 0) {
                int tokenLen = 0;
                if ((bytes[0] & 0xff) == '"') {
                    tokenLen = 1;
                    while (tokenLen < svlen) {
                        int c = bytes[tokenLen++] & 0xff;
                        if (c == '\\') {
                            tokenLen++;
                        } else if (c == '"') {
                            break;
                        }
                    }
                } else {
                    while (tokenLen < svlen) {
                        int c = bytes[tokenLen] & 0xff;
                        boolean ws = c == ' ' || (c >= '\t' && c <= '\r'); // std::isspace
                        if (ws || c == ',' || c == '{' || c == '[' || c == 0 || c == 0x1E) {
                            break;
                        }
                        tokenLen++;
                    }
                }
                if (tokenLen > 0 && tokenLen < svlen) {
                    svlen = tokenLen;
                }
            }
            // Trim trailing whitespace, NUL, and RS; for comma-delimited also trim a root comma.
            while (svlen > 1) {
                int c = bytes[svlen - 1] & 0xff;
                boolean ws = c == ' ' || c == '\t' || c == '\n' || c == '\r';
                if (ws || c == 0 || c == 0x1E
                        || (format == StreamFormat.COMMA_DELIMITED && c == ',')) {
                    svlen--;
                } else {
                    break;
                }
            }
            return new String(bytes, 0, svlen, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /**
     * Release any padded native input owned by this stream (only when created from a
     * {@code byte[]} that required a padded copy). Borrowed views are unaffected.
     */
    @Override
    public void close() {
        if (retained != null) {
            retained.close();
        }
    }

    /** The root element of the parser's document: tape index 1. */
    private DomElement root() {
        return new DomElement(new TapeRef(parser.document(), 1));
    }

    /** The next batch start (absolute), per the stage-1 truncated output. */
    private int nextBatchStart() {
        return batchStart + (int) impl().structuralIndexes().get(INT,
                (long) impl().nStructuralIndexes() * 4);
    }

    /**
     * Run stage 1 over the batch beginning at {@code batchStart0}. Port of
     * {@code document_stream::run_stage1}.
     */
    private ErrorCode runStage1(int batchStart0) {
        long remaining = (long) len - batchStart0;
        boolean finalBatch = remaining <= batchSize;
        Stage1Mode mode;
        switch (format) {
            case JSON_SEQUENCE:
                mode = finalBatch ? Stage1Mode.JSON_SEQUENCE_FINAL : Stage1Mode.JSON_SEQUENCE_PARTIAL;
                break;
            case COMMA_DELIMITED:
                mode = finalBatch ? Stage1Mode.COMMA_DELIMITED_FINAL : Stage1Mode.COMMA_DELIMITED_PARTIAL;
                break;
            default:
                mode = finalBatch ? Stage1Mode.STREAMING_FINAL : Stage1Mode.STREAMING_PARTIAL;
                break;
        }
        long effLen = finalBatch ? remaining : batchSize;
        return impl().stage1(buf.asSlice(batchStart0), effLen, mode);
    }

    // ------------------------------------------------------------------
    // Iteration
    // ------------------------------------------------------------------

    @Override
    public Iterator<DomElement> iterator() {
        return new StreamIterator();
    }

    /**
     * A forward-only iterator over the documents in the stream. Port of
     * {@code document_stream::iterator}.
     */
    private final class StreamIterator implements Iterator<DomElement> {
        private boolean started;
        private boolean prepared;
        private boolean finished;

        /**
         * Load the next document (lazily) by running stage 2, advancing the stream, unless we are
         * already finished or the current document is already prepared.
         */
        private void prepare() {
            if (prepared || finished) {
                return;
            }
            if (error != ErrorCode.SUCCESS && error != ErrorCode.EMPTY) {
                finished = true;
                throw new SimdjsonError(error);
            }
            if (!started) {
                started = true;
                start();
            } else {
                advance();
            }
            if (error == ErrorCode.EMPTY) {
                finished = true;
            } else if (error != ErrorCode.SUCCESS) {
                finished = true;
                throw new SimdjsonError(error);
            }
            prepared = true;
        }

        @Override
        public boolean hasNext() {
            prepare();
            return !finished;
        }

        @Override
        public DomElement next() {
            prepare();
            if (finished) {
                throw new NoSuchElementException("no more documents");
            }
            prepared = false;
            return root();
        }
    }

    /**
     * Start iteration: allocate, run the first batch's stage 1, and load the first document. Port
     * of {@code document_stream::start}.
     */
    private void start() {
        if (error != ErrorCode.SUCCESS) {
            return;
        }
        error = parser.allocate(batchSize, parser.maxDepth());
        if (error != ErrorCode.SUCCESS) {
            return;
        }
        // Mirror document_stream::start(): adopt the parser's number_as_string() setting here,
        // because parseMany() must honour it even on a parser that never ran parse() (the
        // implementation flag is otherwise only set by the parse path and stays stale/false).
        impl().setNumberAsString(parser.numberAsString());
        // Ensure the parser's document has enough capacity.
        if (parser.document().capacity() < batchSize) {
            ErrorCode err = parser.document().allocate(batchSize);
            if (err != ErrorCode.SUCCESS) {
                error = err;
                return;
            }
        }
        batchStart = 0;
        error = runStage1(batchStart);
        while (error == ErrorCode.EMPTY) {
            // In exceptional cases, we may start with an empty block.
            batchStart = nextBatchStart();
            if (batchStart >= len) {
                return;
            }
            error = runStage1(batchStart);
        }
        if (error != ErrorCode.SUCCESS) {
            return;
        }
        docIndex = batchStart + (int) impl().structuralIndexes().get(INT, 0);
        error = impl().stage2Next(parser.document());
    }

    /**
     * Load the next document from the batch, loading another batch if this one is exhausted. Port
     * of {@code document_stream::next}.
     */
    private void advance() {
        if (error != ErrorCode.SUCCESS) {
            return;
        }
        docIndex = batchStart + (int) impl().structuralIndexes().get(INT, (long) impl().nextStructuralIndex() * 4);
        error = impl().stage2Next(parser.document());
        while (error == ErrorCode.EMPTY) {
            batchStart = nextBatchStart();
            if (batchStart >= len) {
                break;
            }
            error = runStage1(batchStart);
            if (error != ErrorCode.SUCCESS) {
                continue;
            }
            docIndex = batchStart + (int) impl().structuralIndexes().get(INT, (long) impl().nextStructuralIndex() * 4);
            error = impl().stage2Next(parser.document());
        }
    }
}