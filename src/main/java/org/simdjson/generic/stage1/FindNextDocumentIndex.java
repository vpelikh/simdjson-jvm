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
                return nStructuralIndexes;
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
            return nStructuralIndexes;
        }
        return 0;
    }

    private static final java.lang.foreign.ValueLayout.OfInt INDEX = java.lang.foreign.ValueLayout.JAVA_INT;
    private static final java.lang.foreign.ValueLayout.OfByte BYTE = java.lang.foreign.ValueLayout.JAVA_BYTE;
}