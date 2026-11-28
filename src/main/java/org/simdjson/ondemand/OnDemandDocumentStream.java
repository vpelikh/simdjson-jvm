package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.DomParserImpl;
import org.simdjson.vector.Simd8;
import org.simdjson.vector.Simd8x64;

import jdk.incubator.vector.ByteVector;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * A forward-only stream of on-demand JSON documents from a single buffer (batched NDJSON and
 * related stream parsing).
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::document_stream}
 * ({@code generic/ondemand/document_stream.h}, {@code document_stream-inl.h}). It subdivides the
 * input into {@code batchSize}-byte windows, runs stage 1 on each batch, and lets the caller
 * iterate the documents contained in each batch.
 *
 * <p>The buffer must be padded to {@code len + SIMDJSON_PADDING}. Unlike the single-document
 * {@link OnDemandParser#iterate}, iteration here is forward-only: each document is produced,
 * consumed, then discarded. Only one iteration may happen at a time per stream.
 *
 * <p>Thread-based background stage 1 ({@code SIMDJSON_THREADS_ENABLED}) is not ported: stage 1
 * runs synchronously batch by batch. The public iteration semantics match the C++ default.
 */
public final class OnDemandDocumentStream implements Iterable<OnDemandDocument> {

    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;
    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** The parser used to run stage 1 (and to own the string buffer). */
    private final OnDemandParser parser;

    /** The raw input buffer (absolute). */
    private final MemorySegment buf;

    /** The input length in bytes. */
    private final int len;

    /** The batch (window) size. */
    private final int batchSize;

    /** The stream format. */
    private final StreamFormat format;

    /** The current document (owns the {@link JsonIterator}); re-anchored between batches. */
    private final OnDemandDocument doc;

    /** The error (or lack thereof) from the current batch/document. */
    private ErrorCode error = ErrorCode.SUCCESS;

    /** The offset of the start of the current batch (within {@link buf}). */
    private int batchStart;

    /** The absolute offset of the current document within {@link buf}. */
    private int docIndex;

    /**
     * Create a document stream. Does not allocate or parse anything until iteration starts.
     *
     * @param parser    the parser used to generate this stream
     * @param buf       the raw padded byte buffer (absolute)
     * @param len       the length of the raw buffer in bytes
     * @param batchSize the window size (raised to at least {@link SimdjsonConstants#MINIMAL_BATCH_SIZE})
     * @param format    the stream format
     */
    OnDemandDocumentStream(OnDemandParser parser, MemorySegment buf, int len, long batchSize,
                           StreamFormat format) {
        this.parser = parser;
        this.buf = buf;
        this.len = len;
        this.batchSize = batchSize <= SimdjsonConstants.MINIMAL_BATCH_SIZE
                ? SimdjsonConstants.MINIMAL_BATCH_SIZE : (int) batchSize;
        this.format = format;
        this.doc = new OnDemandDocument();
    }

    /** The backend parser implementation. */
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
     * The number of bytes that were not parsed at the end of the stream.
     *
     * <p>If this differs from zero, the input was truncated, possibly because incomplete JSON
     * documents were found at the end of the stream. The unparsed bytes are in the interval
     * {@code [sizeInBytes() - truncatedBytes(), sizeInBytes())}.
     *
     * <p>Only call this after iterating through all documents.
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
     * (0x1E), or (for comma-delimited) a root comma.
     *
     * <p>It spans the whole current document, whether or not you have already accessed (part of)
     * the document: {@code currentIndex() + source().length()} is the offset just past the end of
     * the current document, which is useful when reading a stream in chunks. When the stream is in
     * an error state there is no document to walk, and the rest of the input is returned instead.
     *
     * <p>Port of {@code document_stream::iterator::source}. Requires that iteration has begun.
     *
     * @return the current document's source text as a UTF-8 string
     */
    public String source() {
        // On error (e.g., CAPACITY), there is no document to walk: return the rest of
        // the input, as the DOM document_stream does.
        if (error != ErrorCode.SUCCESS) {
            int from = currentIndex();
            return new String(buf.asSlice(from, Math.max(0, len - from)).toArray(ValueLayout.JAVA_BYTE),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
        JsonIterator iter = doc.iter();
        // Always walk from the root of the document, whatever the current position of the
        // document iterator: the user may have already consumed part of the document, so the
        // iterator's current depth must not be used here.
        int depth = 1;
        int curStructIndex = iter.rootPosition();
        MemorySegment structural = impl().structuralIndexes();
        MemorySegment batchBuf = iter.buf();

        // Process the first token to determine if scalar value.
        {
            switch (batchBuf.get(BYTE, structural.get(INT, (long) curStructIndex * 4) & 0xffffffffL) & 0xff) {
                case '{':
                case '[':
                    // Depth=1 already at start of document.
                    break;
                case '}':
                case ']':
                    depth--;
                    break;
                default: { // Scalar value document
                    // The extent is the distance from this document's start to the next
                    // document's start (absolute), except for the last document.
                    int nextIndex = curStructIndex + 1;
                    int nextAbs = batchStart + (structural.get(INT, (long) nextIndex * 4) & 0xffffffff);
                    int svlen = nextAbs - currentIndex();
                    byte[] bytes = buf.asSlice(currentIndex(), Math.max(0, svlen)).toArray(ValueLayout.JAVA_BYTE);
                    // When the scalar is followed by a truncated document, the structural
                    // indexes of that document were dropped and next_index is the end of the
                    // input, so we bound the scalar by scanning the token itself.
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
                    // Trim trailing whitespace, NUL, and RS; for comma-delimited also a root comma.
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
            curStructIndex++;
        }

        // The structural index at n_structural_indexes is the end of the batch, not a
        // token: it must not be read as a closing bracket.
        final int nStructuralIndexes = impl().nStructuralIndexes();
        while (curStructIndex < nStructuralIndexes) {
            switch (batchBuf.get(BYTE, structural.get(INT, (long) curStructIndex * 4) & 0xffffffffL) & 0xff) {
                case '{':
                case '[':
                    depth++;
                    break;
                case '}':
                case ']':
                    depth--;
                    break;
                default:
                    break;
            }
            if (depth == 0) {
                break;
            }
            curStructIndex++;
        }
        // An invalid last document such as "[1 2" is never closed: it runs to the end of the
        // batch, and not one byte past it.
        if (curStructIndex >= nStructuralIndexes) {
            int endSentinel = batchStart + (structural.get(INT, (long) curStructIndex * 4) & 0xffffffff);
            return new String(buf.asSlice(currentIndex(), Math.max(0, endSentinel - currentIndex()))
                    .toArray(ValueLayout.JAVA_BYTE), java.nio.charset.StandardCharsets.UTF_8);
        }
        int endStructural = structural.get(INT, (long) curStructIndex * 4) & 0xffffffff;
        // Absolute one-past-the-end of the document: endStructural + batchStart + 1.
        int end = endStructural + batchStart + 1;
        return new String(buf.asSlice(currentIndex(), Math.max(0, end - currentIndex())).toArray(ValueLayout.JAVA_BYTE),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // Internal helpers (ports of document_stream-inl.h)
    // ------------------------------------------------------------------

    private boolean hasDocumentDelimiter() {
        return format == StreamFormat.NEWLINE_DELIMITED || format == StreamFormat.JSON_SEQUENCE;
    }

    private int documentDelimiter() {
        switch (format) {
            case NEWLINE_DELIMITED:
                return '\n';
            case JSON_SEQUENCE:
                return 0x1E;
            default:
                return 0;
        }
    }

    /**
     * Scan the current batch raw bytes for the next single {@code delimiter} at or past the
     * current token, and move the iterator to the first structural at/after it. Port of
     * {@code document_stream::skip_to_delimiter}.
     *
     * @return {@code false} if no delimiter is found
     */
    private boolean skipToDelimiter(int delimiter) {
        JsonIterator iter = doc.iter();
        MemorySegment batch = buf.asSlice(batchStart);
        int batchLen = Math.min(len - batchStart, batchSize);

        int pos = iter.position();
        int end = iter.endPosition();
        if (pos >= end) {
            return false;
        }
        int here = (int) iter.token().peekOffset(pos);
        if (here >= batchLen) {
            return false;
        }
        int found = findDelimiterSimd(delimiter, batchStart + here, batchStart + batchLen);
        if (found == -1) {
            return false;
        }
        // findDelimiterSimd returns an offset into the raw stream buffer, but the iterator's token
        // positions are relative to the current batch, so re-base before the binary search.
        int foundBatch = found - batchStart;
        // The answer is near `pos`: binary-search the first structural at/after the delimiter.
        int lo = pos;
        int hi = end;
        while (lo < hi) {
            int mid = lo + ((hi - lo) >> 1);
            if ((int) iter.token().peekOffset(mid) < foundBatch) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        iter.setPosition(lo);
        return true;
    }

    /**
     * Find the first occurrence of {@code delimiter} in the raw batch bytes within
     * {@code [absStart, absLimit)} (absolute offsets into {@link #buf}), using a SIMD memchr-style
     * scan. Port of the hardware-accelerated search behind the C++ {@code document_stream::
     * skip_to_delimiter}, which relies on {@code std::memchr} on the padded buffer.
     *
     * <p>The buffer is padded to {@code len + SIMDJSON_PADDING} ({@code buf} itself is sized to the
     * padded capacity), so full 64-byte blocks may be read even past {@code absLimit}. Bits beyond
     * {@code absLimit} are masked out of the block word so stale padding never matches.
     *
     * @param delimiter the byte to search for
     * @param absStart  the first absolute offset to consider (inclusive)
     * @param absLimit  the one-past-end absolute offset (exclusive)
     * @return the absolute offset of the first matching byte, or {@code -1} if none
     */
    private int findDelimiterSimd(int delimiter, int absStart, int absLimit) {
        if (absStart >= absLimit) {
            return -1;
        }
        ByteVector needle = Simd8.splat(delimiter);
        int blockSize = Simd8x64.BLOCK_SIZE;
        // Align the first block down to a 64-byte boundary; leading bytes below absStart are masked.
        long blockStart = ((long) absStart) & ~((long) blockSize - 1);
        long limit = absLimit;
        Simd8x64 simdBlock = Simd8x64.allocate();
        for (long abs = blockStart; abs < limit; abs += blockSize) {
            simdBlock.loadInto(buf, abs);
            long mask = simdBlock.eq(needle);
            // Keep only bits within [absStart, absLimit) relative to this block.
            long block = abs;
            long skip = ((long) absStart) - block;
            long window = block + blockSize <= limit
                    ? (~0L << skip)
                    : ((~0L << skip) & ((1L << (limit - block)) - 1));
            long relevant = mask & window;
            if (relevant != 0) {
                return (int) block + Long.numberOfTrailingZeros(relevant);
            }
        }
        return -1;
    }

    /**
     * Advance the internal document pointer to the next document. Port of
     * {@code document_stream::next_document}.
     */
    private void nextDocument() {
        JsonIterator iter = doc.iter();
        // Iteration stops at the first document that met a fatal error. The error may have
        // abandoned the document's iterator, which then no longer has a parser to walk the rest
        // of the document with. Port of the is_alive() guard in next_document.
        if (!iter.isAlive() || (iter.error() != null && iter.error() != ErrorCode.SUCCESS)) {
            error = iter.error() != null && iter.error() != ErrorCode.SUCCESS
                    ? iter.error() : ErrorCode.TAPE_ERROR;
            return;
        }
        int delimiter = hasDocumentDelimiter() ? documentDelimiter() : 0;
        if (delimiter != 0 && error == ErrorCode.SUCCESS && iter.depth() > 0
                && skipToDelimiter(delimiter)) {
            iter.setDepth(1);
            iter.setStringBufLoc(0);
            iter.setRoot(iter.position());
            return;
        }
        // Go to the next place where depth = 0 (document depth).
        error = iter.skipChild(0);
        if (error != ErrorCode.SUCCESS) {
            return;
        }
        iter.setDepth(1);
        // For comma-delimited format, root-level commas were removed by stage 1, so there is no
        // comma to consume here (unlike the C++ allow_comma_separated path which used consume).
        // Reset the string buffer at the beginning, invalidating the strings.
        iter.setStringBufLoc(0);
        iter.setRoot(iter.position());
    }

    /** The next batch start (absolute), per the stage-1 truncated output. */
    private int nextBatchStart() {
        return batchStart + (int) impl().structuralIndexes().get(INT, (long) impl().nStructuralIndexes() * 4);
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
    public Iterator<OnDemandDocument> iterator() {
        return new StreamIterator();
    }

    /**
     * A forward-only iterator over the documents in the stream. Port of
     * {@code document_stream::iterator}: {@link #hasNext}/{@link #next} mirror C++ {@code begin/end}
     * plus {@code operator++}/{@code operator*}.
     */
    private final class StreamIterator implements Iterator<OnDemandDocument> {
        private boolean started;
        private boolean prepared;
        private boolean finished;

        /**
         * Load the next document (lazily) into {@link OnDemandDocumentStream#doc}, advancing the
         * stream, unless we are already finished or the current document is already prepared.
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
        public OnDemandDocument next() {
            prepare();
            if (finished) {
                throw new NoSuchElementException("no more documents");
            }
            prepared = false;
            return doc;
        }
    }

    /**
     * Start iteration: allocate, run the first batch's stage 1, and anchor the document. Port of
     * {@code document_stream::start}.
     */
    private void start() {
        if (error != ErrorCode.SUCCESS) {
            return;
        }
        error = parser.allocate(batchSize, parser.maxDepth());
        if (error != ErrorCode.SUCCESS) {
            return;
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
        // For json_sequence mode, structural_indexes[0] points to the actual JSON value after the
        // RS delimiter. For regular mode, it is the offset from batch_start to the first document.
        docIndex = batchStart + (int) impl().structuralIndexes().get(INT, 0);
        doc.reanchor(new JsonIterator(buf.asSlice(batchStart), parser));
        doc.iter().setStreaming(true);
    }

    /**
     * Advance to the next document, loading a new batch when the current one is exhausted. Port of
     * {@code document_stream::next}.
     */
    private void advance() {
        if (error != ErrorCode.SUCCESS) {
            return;
        }
        nextDocument();
        if (error != ErrorCode.SUCCESS) {
            return;
        }
        JsonIterator iter = doc.iter();
        int curStructIndex = iter.rootPosition();
        docIndex = batchStart + (int) impl().structuralIndexes().get(INT, (long) curStructIndex * 4);

        // Check if at the end of structural indexes (i.e. at the end of the batch).
        if (curStructIndex >= impl().nStructuralIndexes()) {
            error = ErrorCode.EMPTY;
            // Load another batch (if available).
            while (error == ErrorCode.EMPTY) {
                batchStart = nextBatchStart();
                if (batchStart >= len) {
                    break;
                }
                error = runStage1(batchStart);
                // Re-anchor the iterator to the new window whenever we move to another window.
                iter = new JsonIterator(buf.asSlice(batchStart), parser);
                iter.setStreaming(true);
                doc.reanchor(iter);
                if (error != ErrorCode.SUCCESS) {
                    continue;
                }
                docIndex = batchStart + (int) impl().structuralIndexes().get(INT, 0);
            }
        }
    }
}