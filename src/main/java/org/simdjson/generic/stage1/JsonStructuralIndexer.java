package org.simdjson.generic.stage1;

import org.simdjson.ErrorCode;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.Simd8;
import org.simdjson.internal.SimdArchitecture;
import org.simdjson.vector.Simd8x64;

import jdk.incubator.vector.ByteVector;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Finds the important bits of JSON in 64-byte blocks and adds them to the structural
 * indexes array. This is the generic (cross-kernel) stage-1 indexer.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::json_structural_indexer}
 * ({@code src/generic/stage1/json_structural_indexer.h}), instantiated for
 * {@code STEP_SIZE = 64} (the value used by the westmere/haswell/arm64 kernels; the generic
 * 128-bit species uses {@code step<64>}).
 *
 * <p>For every 64-byte block it scans strings and structural characters via
 * {@link JsonScanner}, validates UTF-8 with a scalar scanner on non-ASCII blocks, and writes the previous
 * block's structural bitmask through {@link BitIndexer}. The {@link #finish} step truncates
 * the index list to complete documents for streaming modes and installs the padding
 * sentinels.
 */
public final class JsonStructuralIndexer {

    /** The step size (bytes per block) used by this indexer. */
    public static final int STEP_SIZE = 64;

    private final JsonScanner scanner = new JsonScanner();
    /**
     * Scalar UTF-8 validator, used for the non-ASCII path. The SIMD {@code Utf8Lookup4} kernel was
     * measured slower here on arm64/NEON (its {@code rearrange}-based byte shifts and materializing
     * {@code lanewise} ops dominate); a branchy scalar scan over a bulk-copied block is ~35% faster
     * stage-1 on non-ASCII corpora (twitter) and never slower on ASCII ones. Recorded (with its
     * provenance caveat) in {@code docs/perf/0003-stage1-scalar-utf8-beats-vector-lookup4.md}.
     */
    private final ScalarUtf8 utf8 = new ScalarUtf8();
    private final byte[] blockBytes = new byte[STEP_SIZE];
    private final MemorySegment blockBytesSeg = MemorySegment.ofArray(blockBytes);
    private final BitIndexer indexer;

    /** Whether the host uses the arm64 classify kernel. The arch probe is a {@code volatile}
     *  read; caching it once here keeps it out of the per-64-byte-block hot loop. */
    private final boolean arm64 = SimdArchitecture.isArm64();

    /** The previous block's structural bitmask (output from the last {@link #next}). */
    private long prevStructurals;

    /** Nonzero if unescaped control characters were found inside strings. */
    private long unescapedCharsError;

    /**
     * @param structuralIndexes the structural index buffer to fill (must be large enough for
     *        all indexes plus padding sentinels)
     */
    public JsonStructuralIndexer(MemorySegment structuralIndexes) {
        this.indexer = new BitIndexer(structuralIndexes);
    }

    /**
     * Scan the whole buffer, fill {@code structuralIndexes}, and return the result.
     *
     * <p>Mirrors {@code json_structural_indexer::index<64>} plus the properties it updates
     * on the parser. The out parameters {@code nStructuralIndexes} and {@code nextStructuralIndex}
     * are written via the setters so the caller (a {@code DomParserImpl}) can persist them.
     *
     * @param buf                 the JSON input (readable for {@code len} bytes plus padding)
     * @param len                 the number of meaningful bytes
     * @param structuralIndexes   the output buffer
     * @param partial             the stage-1 mode
     * @param setNStructuralIndexesCallback invoked with the final count of structural indexes
     * @return {@link ErrorCode#SUCCESS} or an error code
     */
    public static ErrorCode index(MemorySegment buf, long len, MemorySegment structuralIndexes,
                                  Stage1Mode partial, LongSetter setNStructuralIndexesCallback) {
        // We guard the rest of the code so that we can assume that len > 0 throughout.
        if (len == 0) {
            return ErrorCode.EMPTY;
        }
        long effectiveLen = len;
        if (partial.isStreaming()) {
            effectiveLen = BitManipulation.trimPartialUtf8(buf, len);
            // If you end up with an empty window after trimming the partial UTF-8 bytes, then
            // chances are good that you have a UTF-8 formatting error.
            if (effectiveLen == 0) {
                return ErrorCode.UTF8_ERROR;
            }
        }
        BufBlockReader reader = new BufBlockReader(buf, effectiveLen, STEP_SIZE);
        JsonStructuralIndexer indexerRun = new JsonStructuralIndexer(structuralIndexes);

        // Read all but the last block, then take care of the last block.
        while (reader.hasFullBlock()) {
            // Point the cursor straight at buf[blockOffset, blockOffset+64) instead of taking a
            // per-block MemorySegment.asSlice, which allocates a view object every 64 bytes.
            indexerRun.step(reader.buf(), reader.blockOffset(), reader);
        }
        MemorySegment block = MemorySegment.ofArray(new byte[STEP_SIZE]);
        if (reader.getRemainder(block) == 0) {
            return ErrorCode.UNEXPECTED_ERROR;
        }
        indexerRun.step(block, 0, reader);
        return indexerRun.finish(buf, effectiveLen, partial, reader, setNStructuralIndexesCallback);
    }

    /** Callback style setter for out-parameters (C++ "by reference"). */
    public interface LongSetter {
        void set(long value);
    }

    /**
     * Scan one 64-byte block starting at {@code offset} in {@code block}. Mirrors {@code step<64>}.
     */
    private void step(MemorySegment block, long offset, BufBlockReader reader) {
        long backslash = 0, quoteRaw = 0, whitespace = 0, op = 0, unescaped = 0;
        boolean ascii = true;
        for (int i = 0; i < Simd8x64.NUM_CHUNKS; i++) {
            long sh = (long) i * Simd8.SIZE;
            ByteVector c = Simd8.load(block, offset + sh);
            backslash |= Simd8.eqMask(c, Simd8.SPLAT_BACKSLASH) << sh;
            quoteRaw |= Simd8.eqMask(c, Simd8.SPLAT_QUOTE) << sh;
            whitespace |= JsonCharacterBlock.classifyHaswellWhitespaceChunk(c) << sh;
            op |= (arm64 ? JsonCharacterBlock.arm64OpChunk(c) : JsonCharacterBlock.haswellOpChunk(c)) << sh;
            unescaped |= Simd8.controlToBitmask(c) << sh;
            ascii &= Simd8.isAscii(c);
        }
        long escaped = scanner.escaped(backslash);
        long quote = quoteRaw & ~escaped;
        long inString = scanner.finishInString(quote);
        if (!ascii) {
            // Non-ASCII block: bulk-copy it and validate with the scalar scanner. (ASCII blocks
            // need no work even across a run of them, since the scalar state cannot be incomplete.)
            MemorySegment.copy(block, offset, blockBytesSeg, 0, STEP_SIZE);
            for (int j = 0; j < STEP_SIZE; j++) {
                utf8.next(blockBytes[j] & 0xff);
            }
        }
        long nonquoteScalar = ~(op | whitespace) & ~quote;
        long result = nonquoteScalar << 1 | prevScalar;
        prevScalar = nonquoteScalar >>> 63;
        long structuralStart = (op | ((nonquoteScalar | quote) & ~result)) & ~(inString ^ quote);
        indexer.write(reader.blockIndex() - 64, prevStructurals);
        prevStructurals = structuralStart;
        unescapedCharsError |= unescaped & inString;
        reader.advance();
    }

    /** The scanner's scalar fusion carry (mirrors the C++ {@code prev_scalar}). */
    private long prevScalar;

    /**
     * Drops the unclosed string that ends a json_sequence batch and leaves its start in
     * structural indexes {@code [n]}. The last index is its opening quote, unless the quote
     * directly follows an RS: the scanner reads RS as a scalar byte, so it indexes the RS and
     * not the quote. Keep the RS. Port of the C++ {@code drop_json_sequence_unclosed_string}
     * ({@code json_structural_indexer.h}).
     *
     * @param buf     the JSON buffer
     * @param indexer the bit indexer holding the structural indexes
     * @param n       the current number of structural indexes
     * @param len     the length of the current batch buffer
     * @return the number of structural indexes to keep: {@code n - 1} when the dropped entry was
     *         the opening quote, else {@code n} with the quote position written into slot
     *         {@code n} (the scan bound the caller reads back)
     */
    private static long dropJsonSequenceUnclosedString(MemorySegment buf, BitIndexer indexer,
                                                       long n, long len) {
        long quote = indexer.readAt((int) (n - 1));
        if (buf.get(ValueLayout.JAVA_BYTE, quote) == '"') {
            return n - 1;
        }
        while (quote < len && buf.get(ValueLayout.JAVA_BYTE, quote) != '"') {
            quote++;
        }
        indexer.writeAt((int) n, quote);
        return n;
    }

    /**
     * Finish the index scan: write the final iteration's structurals, validate the scanner
     * and UTF-8 state, install padding sentinels, and (for streaming) truncate to complete
     * documents.
     */
    private ErrorCode finish(MemorySegment buf, long len, Stage1Mode partial, BufBlockReader reader,
                             LongSetter setNStructuralIndexesCallback) {
        // Write out the final iteration's structurals.
        indexer.write(reader.blockIndex() - 64, prevStructurals);
        boolean unclosed = scanner.finishUnclosed();
        ErrorCode error = unclosed ? ErrorCode.UNCLOSED_STRING : ErrorCode.SUCCESS;
        // An unclosed string is tolerated only in streaming modes.
        if (partial.isStreaming()) {
            if (error != ErrorCode.SUCCESS && error != ErrorCode.UNCLOSED_STRING) {
                return error;
            }
        } else if (error != ErrorCode.SUCCESS) {
            // Stage 1 must not let an unclosed string hide UTF-8 errors:
            // UNCLOSED_STRING must not mask UTF8_ERROR or UNESCAPED_CHARS raised by the bytes that
            // WERE complete, because callers that tolerate UNCLOSED_STRING (the on-demand
            // allow-incomplete-json role) would otherwise iterate over invalid input. Decision
            // table of the C++ should_we_exit branch in json_structural_indexer::finish():
            // unescaped control characters first, then UTF-8 revalidated over the buffer trimmed
            // with trim_partial_utf8 so a character cut exactly by the end of the input stays part
            // of the unclosed string and remains tolerated ("as when streaming"). This portable
            // kernel models C++'s generic scanner.finish() with only UNCLOSED_STRING as a possible
            // non-SUCCESS code here, so the branch only ever decides how an unclosed string is
            // reported; the streaming tolerance path above keeps its batch-boundary semantics.
            if (unescapedCharsError != 0) {
                return ErrorCode.UNESCAPED_CHARS;
            }
            // Mirrors `checker.errors() != SUCCESS && !generic_validate_utf8(buf,
            // trim_partial_utf8(buf, len))`: rescan the prefix up to the last complete character
            // only when the live checker flagged something; the zero padding the block scanner
            // fed past `len` can turn an end-cut character into a hard flag, which is exactly the
            // case the trimmed revalidation forgives.
            if ((utf8.hasError() || utf8.incomplete())
                    && !Utf8Validator.validateUtf8(buf, BitManipulation.trimPartialUtf8(buf, len))) {
                return ErrorCode.UTF8_ERROR;
            }
            return error;
        }
        boolean haveUnclosedString = (error == ErrorCode.UNCLOSED_STRING);

        if (unescapedCharsError != 0) {
            return ErrorCode.UNESCAPED_CHARS;
        }
        long n = indexer.count();
        // Install On-Demand padding sentinels: the repeated len and a zero terminator.
        indexer.writeAt((int) n, len);
        indexer.writeAt((int) (n + 1), len);
        indexer.writeAt((int) (n + 2), 0);
        // A valid JSON file cannot have zero structural indexes - we should have found something.
        if (n == 0) {
            // C++ returns EMPTY with n_structural_indexes already 0. Publish the count here too,
            // otherwise a stale non-zero count makes document_stream's next_batch_start() re-derive
            // the previous boundary and the same batch is re-parsed forever.
            setNStructuralIndexesCallback.set(0);
            return ErrorCode.EMPTY;
        }
        if ((long) indexer.readAt((int) (n - 1)) > len) {
            return ErrorCode.UNEXPECTED_ERROR;
        }

        long finalN = n;
        if (partial == Stage1Mode.STREAMING_PARTIAL) {
            // If we have an unclosed string, then the last structural will be the quote and we
            // want to make sure to omit it.
            if (haveUnclosedString) {
                finalN--;
                if (finalN == 0) {
                    // White space before a document the batch cut: a later batch starting at
                    // the document may hold it, so report EMPTY and resume at the first
                    // structural (slot 0), not CAPACITY (C++ finish, #3095).
                    if (indexer.readAt(0) == 0) {
                        return ErrorCode.CAPACITY;
                    }
                    setNStructuralIndexesCallback.set(0);
                    return ErrorCode.EMPTY;
                }
            }
            // Truncate the input to the end of the last complete document (or zero).
            // A root scalar (number/true/false/null) whose token reaches the window end may be
            // incomplete, so defer the last document in that case instead of truncating it.
            boolean deferLast = !haveUnclosedString
                    && FindNextDocumentIndex.endsWithPartialScalar(buf, indexer.segment(), (int) finalN, len);
            // A last document that ends with '{', '[', ',' or ':', or that is followed by ',',
            // ':', ']' or '}', is invalid JSON yet may balance its brackets; leave it to the next
            // batch so the batch ends between two documents (ends_with_unfinished_document).
            boolean unfinished = FindNextDocumentIndex.endsWithUnfinishedDocument(
                    buf, indexer.segment(), (int) finalN);
            long newCount = FindNextDocumentIndex.findNextDocumentIndex(
                    buf, indexer.segment(), (int) finalN, deferLast || unfinished);
            if (newCount == 0 && finalN > 0) {
                // The batch holds a single document, whose brackets balance but which cannot be
                // valid JSON: it is not too big, it is invalid.
                if (unfinished && FindNextDocumentIndex.findNextDocumentIndex(
                        buf, indexer.segment(), (int) finalN, deferLast) != 0) {
                    return ErrorCode.TAPE_ERROR;
                }
                if (indexer.readAt(0) == 0) {
                    // If the buffer is partial and we started at index 0 but the document is
                    // incomplete, it's too big to parse.
                    return ErrorCode.CAPACITY;
                } else {
                    // It is possible that the document could be parsed, we just had a lot of
                    // white space. The count must be set to 0 so that document_stream's
                    // next_batch_start() advances past this batch (slot 0 holds the resume
                    // offset); otherwise the same bytes are re-parsed forever. Mirrors the
                    // C++ `parser.n_structural_indexes = 0; return EMPTY;`.
                    setNStructuralIndexesCallback.set(0);
                    return ErrorCode.EMPTY;
                }
            }
            finalN = newCount;
        } else if (partial == Stage1Mode.STREAMING_FINAL) {
            if (haveUnclosedString) {
                finalN--;
            }
            // Truncate the input to the end of the last complete document (or zero).
            // People often load their data in bulk without being careful, so trailing garbage
            // (an unterminated final document) is deliberately ignored.
            finalN = FindNextDocumentIndex.findNextDocumentIndex(buf, indexer.segment(), (int) finalN);
            // Store the initial n so the client can tell whether we used truncation.
            indexer.writeAt((int) (finalN + 1), indexer.readAt((int) finalN));
            // This next line is critical, do not change it unless you understand what you are doing.
            indexer.writeAt((int) finalN, len);
            if (finalN == 0) {
                // Tolerate an unclosed string / trailing garbage at the very end. The count must
                // be published (0) so document_stream's next_batch_start() reads the boundary
                // written above instead of looping on the same batch.
                setNStructuralIndexesCallback.set(0);
                return ErrorCode.EMPTY;
            }
        } else if (partial == Stage1Mode.JSON_SEQUENCE_PARTIAL) {
            // RFC 7464: use RS positions for batch boundaries.
            if (haveUnclosedString) {
                finalN = dropJsonSequenceUnclosedString(buf, indexer, finalN, len);
                if (finalN == 0) {
                    return ErrorCode.CAPACITY;
                }
            }
            // A discarded unclosed string caps how far the filter may scan.
            long scanLen = haveUnclosedString ? indexer.readAt((int) finalN) : len;
            long newCount = FindNextDocumentIndex.findNextDocumentIndexJsonSequence(
                    buf, indexer.segment(), (int) finalN, len, false, scanLen);
            if (newCount == FindNextDocumentIndex.DOCUMENT_TOO_LARGE) {
                return ErrorCode.CAPACITY;
            }
            if (newCount == 0) {
                // An EMPTY batch must still advance next_batch_start, or document_stream
                // re-parses the same bytes forever. The filter stored the resume offset in slot 0.
                // CAPACITY when it cannot.
                long nextBatchStart = indexer.readAt(0);
                if (nextBatchStart == 0) {
                    return ErrorCode.CAPACITY;
                }
                setNStructuralIndexesCallback.set(0);
                return ErrorCode.EMPTY;
            }
            finalN = newCount;
            // The next batch starts at an RS, which the On-Demand API never reads as a string, a
            // container or a separator. But an invalid last document may make it skip that RS as
            // a value: repeat the boundary, so that the index past it is not the next record,
            // which can be a string that does not close in this batch. Mirrors the extra
            // structural_indexes[n_structural_indexes + 1] write in stage 1's finish.
            indexer.writeAt((int) (finalN + 1), indexer.readAt((int) finalN));
        } else if (partial == Stage1Mode.JSON_SEQUENCE_FINAL) {
            // RFC 7464: final batch, last document extends to EOF.
            // A discarded unclosed string caps how far the filter may scan.
            if (haveUnclosedString) {
                finalN = dropJsonSequenceUnclosedString(buf, indexer, finalN, len);
            }
            long scanLen = haveUnclosedString ? indexer.readAt((int) finalN) : len;
            finalN = FindNextDocumentIndex.findNextDocumentIndexJsonSequence(
                    buf, indexer.segment(), (int) finalN, len, true, scanLen);
            indexer.writeAt((int) (finalN + 1), indexer.readAt((int) finalN));
            indexer.writeAt((int) finalN, len);
            if (finalN == 0) {
                setNStructuralIndexesCallback.set(0);
                return ErrorCode.EMPTY;
            }
        } else if (partial == Stage1Mode.COMMA_DELIMITED_PARTIAL) {
            // Comma-delimited: filter root-level commas, use comma positions for batch boundaries.
            if (haveUnclosedString) {
                finalN--;
                if (finalN == 0) {
                    // As in streaming_partial: white space before the cut document means a
                    // batch starting at the document may hold it; EMPTY advances there.
                    if (indexer.readAt(0) == 0) {
                        return ErrorCode.CAPACITY;
                    }
                    setNStructuralIndexesCallback.set(0);
                    return ErrorCode.EMPTY;
                }
            }
            long newCount = FindNextDocumentIndex.filterCommaDelimited(
                    buf, indexer.segment(), (int) finalN, len, false);
            if (newCount == FindNextDocumentIndex.DOCUMENT_TOO_LARGE) {
                return ErrorCode.CAPACITY;
            }
            if (newCount == 0) {
                // An EMPTY batch must still advance next_batch_start, or document_stream
                // re-parses the same bytes forever. The filter stored the resume offset in slot 0.
                // CAPACITY when it cannot.
                long nextBatchStart = indexer.readAt(0);
                if (nextBatchStart == 0) {
                    return ErrorCode.CAPACITY;
                }
                setNStructuralIndexesCallback.set(0);
                return ErrorCode.EMPTY;
            }
            finalN = newCount;
        } else if (partial == Stage1Mode.COMMA_DELIMITED_FINAL) {
            // Comma-delimited: final batch, last document extends to EOF.
            if (haveUnclosedString) {
                finalN--;
            }
            finalN = FindNextDocumentIndex.filterCommaDelimited(
                    buf, indexer.segment(), (int) finalN, len, true);
            indexer.writeAt((int) (finalN + 1), indexer.readAt((int) finalN));
            indexer.writeAt((int) finalN, len);
            if (finalN == 0) {
                setNStructuralIndexesCallback.set(0);
                return ErrorCode.EMPTY;
            }
        }

        // UTF-8 validation errors are only meaningful after the whole input is consumed;
        // the C++ code folds them in here (check_eof + errors()).
        // UTF-8 validation errors are only meaningful after the whole input is consumed.
        if (utf8.hasError() || utf8.incomplete()) {
            return ErrorCode.UTF8_ERROR;
        }
        setNStructuralIndexesCallback.set(finalN);
        return ErrorCode.SUCCESS;
    }
}