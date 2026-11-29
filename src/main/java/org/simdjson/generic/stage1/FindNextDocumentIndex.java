package org.simdjson.generic.stage1;

import java.lang.foreign.MemorySegment;

/**
 * Finds the last structural position that makes up a complete document (NDJSON / streaming
 * document splitting).
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::find_next_document_index}
 * ({@code src/generic/stage1/find_next_document_index.h}).
 *
 * <p>It walks the structural indexes backwards, tracking the depth of open/closed braces and
 * brackets, to find the boundary after which the next document begins.
 */
public final class FindNextDocumentIndex {

    private FindNextDocumentIndex() {
        // no instantiation
    }

    /**
     * Sentinel value returned to indicate a document started but didn't fit
     * (CAPACITY error), as opposed to {@code 0} which means no document content found
     * (EMPTY). Port of the C++ {@code DOCUMENT_TOO_LARGE} constant.
     */
    public static final int DOCUMENT_TOO_LARGE = -1;

    /** RFC 7464 record separator (0x1E). */
    private static final int RS = 0x1E;

    /**
     * For RFC 7464 JSON text sequences, filter RS from structural indexes and find batch
     * boundaries.
     *
     * <p>In JSON sequence mode, RS (0x1E) marks the start of each JSON text. RS bytes
     * appear in structural_indexes as they are classified as scalars. This function:
     * <ol>
     *   <li>scans {@code structuralIndexes} to find and count RS positions,</li>
     *   <li>filters RS out of {@code structuralIndexes} in-place (returning the number of
     *       {@code int} values to keep), and</li>
     *   <li>determines the batch boundary based on the RS positions and stores it at
     *       {@code structuralIndexes[returned count]} (the same slot
     *       {@code document_stream::next_batch_start} reads).</li>
     * </ol>
     *
     * @param buf                 the JSON buffer
     * @param structuralIndexes   the structural index array (filtered in place; also receives the
     *                            next-batch boundary at the returned index on a valid partial batch)
     * @param nStructuralIndexes  how many structural indexes are populated
     * @param len                 the length of the current batch buffer
     * @param isFinal             {@code true} if this is the final batch (no more data coming)
     * @return the number of structural indexes to keep (after RS filtering), {@code 0} if no
     *         document content found (EMPTY), or {@link #DOCUMENT_TOO_LARGE} if a document
     *         started but didn't fit (CAPACITY)
     */
    public static int findNextDocumentIndexJsonSequence(MemorySegment buf,
                                                        MemorySegment structuralIndexes,
                                                        int nStructuralIndexes,
                                                        long len,
                                                        boolean isFinal) {
        return findNextDocumentIndexJsonSequence(buf, structuralIndexes, nStructuralIndexes, len, isFinal, len);
    }

    /**
     * Overload of {@link #findNextDocumentIndexJsonSequence(MemorySegment, MemorySegment, int, long, boolean)}
     * that additionally bounds value-start detection by {@code scanLen}.
     *
     * <p>When the batch contains only RS markers the partial-batch resume offset (see
     * {@code next_batch_start} in the C++ caller) is written to {@code structuralIndexes[0]}, the
     * slot {@code document_stream} reads for an EMPTY batch. This mirrors the C++ caller assigning
     * {@code parser.structural_indexes[0] = next_batch_start}.
     *
     * @param scanLen offset past which no value start may be derived; equals {@code len} unless
     *                stage 1 dropped a trailing unclosed string (whose bytes it never validated)
     */
    public static int findNextDocumentIndexJsonSequence(MemorySegment buf,
                                                        MemorySegment structuralIndexes,
                                                        int nStructuralIndexes,
                                                        long len,
                                                        boolean isFinal,
                                                        long scanLen) {
        if (nStructuralIndexes == 0) {
            structuralIndexes.set(INDEX, 0L, (int) len);
            return 0;
        }

        // The EOF sentinel: len, or where a discarded unclosed string starts.
        final int sentinel = structuralIndexes.get(INDEX, (long) nStructuralIndexes * 4);
        int writeIdx = 0;
        int lastRsPos = 0;
        int rsCount = 0;

        for (int readIdx = 0; readIdx < nStructuralIndexes; readIdx++) {
            final int pos = structuralIndexes.get(INDEX, (long) readIdx * 4);
            if ((buf.get(BYTE, pos) & 0xff) == RS) {
                // This is an RS character - find the actual JSON value start.
                lastRsPos = pos;
                rsCount++;
                // Skip past this RS and any whitespace *and any additional RSes* to locate
                // the real value. Consecutive RSes are degenerate "empty records" per RFC 7464;
                // we collapse them here.
                int valueStart = pos + 1;
                while (valueStart < scanLen) {
                    int c = buf.get(BYTE, valueStart) & 0xff;
                    if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                        valueStart++;
                    } else if (c == RS) {
                        lastRsPos = valueStart;
                        rsCount++;
                        valueStart++;
                    } else {
                        break;
                    }
                }
                // If the scanner emitted additional structurals inside the whitespace+RS run we
                // just walked over, skip past them so we do not double-count or double-emit.
                while (readIdx + 1 < nStructuralIndexes
                        && structuralIndexes.get(INDEX, (long) (readIdx + 1) * 4) < valueStart) {
                    readIdx++;
                }
                // Check if the value start is an operator (always present in scanner
                // structural_indexes) or a scalar-like start (which may be missing and must be
                // added here). '"' is NOT always in structural_indexes.
                if (valueStart < scanLen) {
                    int c = buf.get(BYTE, valueStart) & 0xff;
                    boolean isOperator = (c == '{' || c == '}' || c == '[' || c == ']'
                            || c == ':' || c == ',');
                    boolean alreadyEmitted = (readIdx + 1 < nStructuralIndexes
                            && structuralIndexes.get(INDEX, (long) (readIdx + 1) * 4) == valueStart);
                    if (!isOperator && !alreadyEmitted) {
                        structuralIndexes.set(INDEX, (long) writeIdx * 4, valueStart);
                        writeIdx++;
                    }
                }
            } else {
                // Not RS, copy to output.
                structuralIndexes.set(INDEX, (long) writeIdx * 4, pos);
                writeIdx++;
            }
        }

        // Compaction left a stale index in the slot past the end: restore the EOF sentinel
        // that stage 1 had planted there, which {@code document_stream::truncated_bytes()}
        // reads after a final batch.
        structuralIndexes.set(INDEX, (long) writeIdx * 4, sentinel);

        if (writeIdx == 0) {
            // Only RS markers here: the last one opens a record continuing past the window, so
            // that is where the next batch resumes. Without this, document_stream would re-parse
            // the same bytes forever. The resume offset is stored at structuralIndexes[0], the
            // slot the caller reads for an EMPTY batch; it defaults to len (end of buffer).
            structuralIndexes.set(INDEX, 0L, (!isFinal && rsCount > 0) ? lastRsPos : (int) len);
            return 0;
        }
        if (rsCount == 0) {
            if (isFinal) {
                // No RS found; for final batch, try generic boundary detection.
                return findNextDocumentIndex(buf, structuralIndexes, writeIdx);
            }
            // No RS and not final: no complete document can be confirmed. Resume at end of buffer.
            structuralIndexes.set(INDEX, 0L, (int) len);
            return 0;
        }

        if (isFinal) {
            // A cut number must not be parsed into padding the caller does not initialize.
            // Leave that record to truncatedBytes(), as streaming_final does (C++ #3122
            // replaced returning everything here with generic boundary detection).
            return findNextDocumentIndex(buf, structuralIndexes, writeIdx);
        }

        // Partial batch: need to find complete documents only.
        if (rsCount < 2) {
            // Only one RS: at most one document that may be incomplete.
            return writeIdx > 0 ? DOCUMENT_TOO_LARGE : 0;
        }

        // We have at least 2 RS markers. The last complete document ends before lastRsPos.
        int keepCount = 0;
        for (int i = writeIdx; i > 0; i--) {
            if (structuralIndexes.get(INDEX, (long) (i - 1) * 4) < lastRsPos) {
                keepCount = i;
                break;
            }
        }
        if (keepCount == 0) {
            // No complete document; resume at the last RS (the slot the caller reads for an
            // EMPTY batch).
            structuralIndexes.set(INDEX, 0L, lastRsPos);
            return 0;
        }
        // Store the next-batch boundary at the kept-count slot (what
        // document_stream::next_batch_start reads), mirroring the C++ caller writing
        // structural_indexes[n_structural_indexes] = next_batch_start.
        structuralIndexes.set(INDEX, (long) keepCount * 4, lastRsPos);
        return keepCount;
    }

    /**
     * Filter comma-delimited documents by removing root-level commas from structural indexes.
     *
     * <p>For comma-delimited format like {@code {...},{...},{...}}}, the commas that separate
     * documents (depth 0) are removed while commas inside arrays and objects (depth &gt; 0) are
     * preserved. After filtering, the structural indexes look like whitespace-delimited
     * documents, so {@link #findNextDocumentIndex} works unchanged.
     *
     * @param buf                the JSON buffer
     * @param structuralIndexes  the structural index array (filtered in place; also receives the
     *                           next-batch boundary at the returned index on a valid partial batch)
     * @param nStructuralIndexes how many structural indexes are populated
     * @param len                the length of the current batch buffer
     * @param isFinal            {@code true} if this is the final batch (no more data coming)
     * @return the number of structural indexes to keep, {@code 0} if no document content found
     *         (EMPTY), or {@link #DOCUMENT_TOO_LARGE} if a document started but didn't fit
     *         (CAPACITY)
     */
    public static int filterCommaDelimited(MemorySegment buf, MemorySegment structuralIndexes,
                                           int nStructuralIndexes, long len, boolean isFinal) {
        if (nStructuralIndexes == 0) {
            structuralIndexes.set(INDEX, 0L, (int) len);
            return 0;
        }

        int depth = 0;
        // The EOF sentinel: len, or where a discarded unclosed string starts.
        final int sentinel = structuralIndexes.get(INDEX, (long) nStructuralIndexes * 4);
        int writeIdx = 0;
        int lastRootCommaPos = 0;
        int rootCommaCount = 0;

        for (int i = 0; i < nStructuralIndexes; i++) {
            int idx = structuralIndexes.get(INDEX, (long) i * 4);
            int c = buf.get(BYTE, idx) & 0xff;
            switch (c) {
                case '{':
                case '[':
                    depth++;
                    structuralIndexes.set(INDEX, (long) writeIdx * 4, idx);
                    writeIdx++;
                    break;
                case '}':
                case ']':
                    depth--;
                    structuralIndexes.set(INDEX, (long) writeIdx * 4, idx);
                    writeIdx++;
                    break;
                case ',':
                    if (depth == 0) {
                        // Root-level comma = document boundary, skip it.
                        lastRootCommaPos = idx;
                        rootCommaCount++;
                        break;
                    }
                    structuralIndexes.set(INDEX, (long) writeIdx * 4, idx);
                    writeIdx++;
                    break;
                default:
                    // Colons, scalars, etc.
                    structuralIndexes.set(INDEX, (long) writeIdx * 4, idx);
                    writeIdx++;
                    break;
            }
        }

        // Compaction left a stale index in the slot past the end: restore the EOF sentinel
        // that stage 1 had planted there, which {@code document_stream::truncated_bytes()}
        // reads after a final batch.
        structuralIndexes.set(INDEX, (long) writeIdx * 4, sentinel);

        if (writeIdx == 0) {
            structuralIndexes.set(INDEX, 0L, (int) len);
            return 0;
        }
        if (isFinal) {
            // Final batch: use standard boundary detection on filtered indexes.
            return findNextDocumentIndex(buf, structuralIndexes, writeIdx);
        }
        if (rootCommaCount == 0) {
            // No root commas found; we cannot confirm any document is complete. The whole
            // batch might be one incomplete document, but if white space comes before it, a
            // batch that starts at the document may hold it: resume at the first structural
            // index, the slot the caller reads for an EMPTY batch (C++ #3095).
            if (structuralIndexes.get(INDEX, 0L) > 0) {
                return 0;
            }
            return DOCUMENT_TOO_LARGE;
        }

        // We have at least one root comma. Documents before the last comma are complete; the
        // next batch resumes right after it.
        int resumeOffset = lastRootCommaPos + 1;

        // Documents before the last comma are complete.
        int keepCount = 0;
        for (int i = writeIdx; i > 0; i--) {
            if (structuralIndexes.get(INDEX, (long) (i - 1) * 4) < lastRootCommaPos) {
                keepCount = i;
                break;
            }
        }
        if (keepCount == 0) {
            // No complete document; store the resume offset at structuralIndexes[0], the slot the
            // caller reads for an EMPTY batch (mirrors parser.structural_indexes[0] = next_batch_start).
            structuralIndexes.set(INDEX, 0L, resumeOffset);
            return 0;
        }
        // Use standard boundary detection on the complete portion.
        int count = findNextDocumentIndex(buf, structuralIndexes, keepCount);
        if (count != 0) {
            // Store the next-batch boundary at the kept-count slot (what
            // document_stream::next_batch_start reads), mirroring the C++ caller writing
            // structural_indexes[n_structural_indexes] = next_batch_start.
            structuralIndexes.set(INDEX, (long) count * 4, resumeOffset);
            return count;
        }
        // No complete document after boundary detection; resume offset goes to slot 0 (EMPTY).
        structuralIndexes.set(INDEX, 0L, resumeOffset);
        return 0;
    }

    /**
     * Find the next document index (the number of structural indexes that make up complete
     * documents seen so far).
     *
     * @param buf                the JSON buffer (used to read the structural characters)
     * @param structuralIndexes  the array of structural indexes
     * @param nStructuralIndexes how many structural indexes are populated
     * @return the number of structural indexes that form complete documents, or {@code 0} if
     *         the remaining data is not a complete document
     */
    public static int findNextDocumentIndex(MemorySegment buf, MemorySegment structuralIndexes, int nStructuralIndexes) {
        return findNextDocumentIndex(buf, structuralIndexes, nStructuralIndexes, false);
    }

    /**
     * Whether the batch ends in the middle of a root scalar ({@code number}/{@code true}/
     * {@code false}/{@code null}).
     *
     * <p>Port of the C++ {@code ends_with_partial_scalar}. A partial window may end inside a root
     * scalar token whose bytes are not yet complete; such a trailing document must be deferred to
     * the next batch instead of being treated as a complete document. Strings (ending in
     * {@code "}) and containers are not affected.
     *
     * @param buf                the JSON buffer
     * @param structuralIndexes  the array of structural indexes
     * @param nStructuralIndexes how many structural indexes are populated
     * @param len                the length of the current batch buffer
     * @return whether the batch ends with a partial scalar
     */
    public static boolean endsWithPartialScalar(MemorySegment buf, MemorySegment structuralIndexes,
                                                int nStructuralIndexes, long len) {
        int f = buf.get(BYTE, structuralIndexes.get(INDEX, (long) (nStructuralIndexes - 1) * 4)) & 0xff;
        int e = buf.get(BYTE, len - 1) & 0xff;
        return f != '{' && f != '[' && f != '}' && f != ']' && f != ':' && f != ',' && f != '"'
                && e != ' ' && e != '\t' && e != '\n' && e != '\r';
    }

    /**
     * Whether a partial batch ends in the middle of a document: an invalid one whose brackets
     * balance, like {@code [,1],}.
     *
     * <p>Port of the C++ {@code ends_with_unfinished_document}. The structural index past the
     * last one of a partial batch is where the next batch starts: it can be a string that does
     * not close within the batch. The On-Demand API reads a value or a key only after '{', '[',
     * ',' or ':', and moves past a token without reading it as a value only when that token is
     * ',', ':', ']' or '}'. A last document that ends with '{', '[', ',' or ':', or that is
     * followed by ',', ':', ']' or '}', is invalid JSON, yet its brackets may balance: walking
     * it, the On-Demand API could read the next batch as a value. Stage 1 leaves such a document
     * to the next batch, so that the batch ends between two documents.
     *
     * @param buf                the JSON buffer
     * @param structuralIndexes  the array of structural indexes
     * @param nStructuralIndexes how many structural indexes are populated
     * @return whether the batch ends with an unfinished (invalid) document
     */
    public static boolean endsWithUnfinishedDocument(MemorySegment buf, MemorySegment structuralIndexes,
                                                     int nStructuralIndexes) {
        int last = structuralIndexes.get(INDEX, (long) (nStructuralIndexes - 1) * 4);
        int next = structuralIndexes.get(INDEX, (long) nStructuralIndexes * 4);
        int lastChar = buf.get(BYTE, last) & 0xff;
        int nextChar = buf.get(BYTE, next) & 0xff;
        return lastChar == '{' || lastChar == '[' || lastChar == ',' || lastChar == ':'
                || nextChar == ',' || nextChar == ':' || nextChar == ']' || nextChar == '}';
    }

    /**
     * Find the next document index, optionally deferring the last document.
     *
     * @param deferLast when {@code true} and the last structural would otherwise be returned, the
     *                  index {@code i} (start of the incomplete trailing document) is returned
     *                  instead, so the caller defers the trailing partial scalar.
     */
    public static int findNextDocumentIndex(MemorySegment buf, MemorySegment structuralIndexes,
                                            int nStructuralIndexes, boolean deferLast) {
        // Variant: do not count separately, just figure out depth
        if (nStructuralIndexes == 0) { return 0; }
        int arrCnt = 0;
        int objCnt = 0;
        for (int i = nStructuralIndexes - 1; i > 0; i--) {
            int idxb = structuralIndexes.get(INDEX, (long) i * 4);
            switch (buf.get(BYTE, idxb)) {
                case ':':
                case ',':
                    continue;
                case '}':
                    objCnt--;
                    continue;
                case ']':
                    arrCnt--;
                    continue;
                case '{':
                    objCnt++;
                    break;
                case '[':
                    arrCnt++;
                    break;
            }
            int idxa = structuralIndexes.get(INDEX, (long) (i - 1) * 4);
            switch (buf.get(BYTE, idxa)) {
                case '{':
                case '[':
                case ':':
                case ',':
                    continue;
            }
            // Last document is complete, so the next document will appear after!
            if (arrCnt == 0 && objCnt == 0) {
                return deferLast ? i : nStructuralIndexes;
            }
            // Last document is incomplete; mark the document at i + 1 as the next one
            return i;
        }
        // If we made it to the end, we want to finish counting to see if we have a full document.
        switch (buf.get(BYTE, structuralIndexes.get(INDEX, 0))) {
            case '}':
                objCnt--;
                break;
            case ']':
                arrCnt--;
                break;
            case '{':
                objCnt++;
                break;
            case '[':
                arrCnt++;
                break;
        }
        if (arrCnt == 0 && objCnt == 0) {
            // We have a complete document.
            return deferLast ? 0 : nStructuralIndexes;
        }
        return 0;
    }

    private static final java.lang.foreign.ValueLayout.OfInt INDEX = java.lang.foreign.ValueLayout.JAVA_INT;
    private static final java.lang.foreign.ValueLayout.OfByte BYTE = java.lang.foreign.ValueLayout.JAVA_BYTE;
}