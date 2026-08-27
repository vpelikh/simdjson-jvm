package org.simdjson.benchmark.harness;

/**
 * Per-file structural statistics, port of {@code benchmark/benchmarker.h}'s {@code json_stats}.
 *
 * <p>The C++ {@code json_stats} walks the input in 64-byte blocks and records, for each block, whether
 * it contains UTF-8, an escape, or 0/1+/8+/16+ structural characters, plus how often each of those
 * predicates <em>flips</em> from one block to the next. Those counts are what {@code benchfeatures.cpp}
 * needs to attribute stage-1 time to branch mispredictions.
 *
 * <p>Computing the distribution only needs the byte content and the structural-index array produced
 * by stage 1, both of which the port exposes ({@code DomParserImpl.structuralIndexes()} and
 * {@code nStructuralIndexes()}), so this is a faithful port rather than an approximation.
 */
public record JsonStats(
        long bytes,
        long blocks,
        long structurals,
        long blocksWithUtf8,
        long blocksWithUtf8Flipped,
        long blocksWithEscapes,
        long blocksWithEscapesFlipped,
        long blocksWith0Structurals,
        long blocksWith0StructuralsFlipped,
        long blocksWith1Structural,
        long blocksWith1StructuralFlipped,
        long blocksWith8Structurals,
        long blocksWith8StructuralsFlipped,
        long blocksWith16Structurals,
        long blocksWith16StructuralsFlipped) {

    /** The block size used by the C++ analysis ({@code BYTES_PER_BLOCK = 64}). */
    public static final int BYTES_PER_BLOCK = 64;

    /**
     * Compute the block statistics for a document.
     *
     * @param json the raw JSON bytes
     * @param jsonLength the number of content bytes in {@code json}
     * @param structuralIndexes the stage-1 structural indexes (ascending byte offsets)
     * @param nStructuralIndexes the number of valid entries in {@code structuralIndexes}
     */
    public static JsonStats of(byte[] json, int jsonLength, long[] structuralIndexes, int nStructuralIndexes) {
        // The first structural index is the sentinel (offset 0); C++ subtracts it.
        long structurals = Math.max(0, nStructuralIndexes - 1);
        long blocks = (jsonLength + BYTES_PER_BLOCK - 1) / BYTES_PER_BLOCK;

        long utf8 = 0;
        long utf8Flipped = 0;
        long escapes = 0;
        long escapesFlipped = 0;
        boolean lastUtf8 = false;
        boolean lastEscape = false;
        for (long block = 0; block < blocks; block++) {
            int start = (int) (block * BYTES_PER_BLOCK);
            int end = (int) Math.min(start + BYTES_PER_BLOCK, jsonLength);
            boolean hasUtf8 = false;
            boolean hasEscape = false;
            for (int i = start; i < end; i++) {
                int b = json[i] & 0xFF;
                if (b >= 0x80) {
                    hasUtf8 = true;
                }
                if (b == '\\') {
                    hasEscape = true;
                }
            }
            if (hasUtf8) {
                utf8++;
            }
            if (block > 0 && lastUtf8 != hasUtf8) {
                utf8Flipped++;
            }
            lastUtf8 = hasUtf8;
            if (hasEscape) {
                escapes++;
            }
            if (block > 0 && lastEscape != hasEscape) {
                escapesFlipped++;
            }
            lastEscape = hasEscape;
        }

        long zero = 0;
        long zeroFlipped = 0;
        long one = 0;
        long oneFlipped = 0;
        long eight = 0;
        long eightFlipped = 0;
        long sixteen = 0;
        long sixteenFlipped = 0;
        boolean lastZero = false;
        boolean lastOne = false;
        boolean lastEight = false;
        boolean lastSixteen = false;
        int structural = 0;
        for (long block = 0; block < blocks; block++) {
            long blockEnd = (block + 1) * BYTES_PER_BLOCK;
            int inBlock = 0;
            while (structural < nStructuralIndexes && structuralIndexes[structural] < blockEnd) {
                inBlock++;
                structural++;
            }
            boolean has0 = inBlock == 0;
            if (has0) {
                zero++;
            }
            if (block > 0 && lastZero != has0) {
                zeroFlipped++;
            }
            lastZero = has0;

            boolean has1 = inBlock >= 1;
            if (has1) {
                one++;
            }
            if (block > 0 && lastOne != has1) {
                oneFlipped++;
            }
            lastOne = has1;

            boolean has8 = inBlock >= 8;
            if (has8) {
                eight++;
            }
            if (block > 0 && lastEight != has8) {
                eightFlipped++;
            }
            lastEight = has8;

            boolean has16 = inBlock >= 16;
            if (has16) {
                sixteen++;
            }
            if (block > 0 && lastSixteen != has16) {
                sixteenFlipped++;
            }
            lastSixteen = has16;
        }

        return new JsonStats(jsonLength, blocks, structurals,
                utf8, utf8Flipped, escapes, escapesFlipped,
                zero, zeroFlipped, one, oneFlipped,
                eight, eightFlipped, sixteen, sixteenFlipped);
    }

    /** A one-line summary in the shape the C++ tool prints (structure/utf8/escape block counts). */
    public String summary() {
        return String.format(
                "bytes=%d blocks=%d structurals=%d | utf8=%d(%d flip) escapes=%d(%d flip) | "
                        + "0-struct=%d(%d) 1+-struct=%d(%d) 8+-struct=%d(%d) 16+-struct=%d(%d)",
                bytes, blocks, structurals,
                blocksWithUtf8, blocksWithUtf8Flipped, blocksWithEscapes, blocksWithEscapesFlipped,
                blocksWith0Structurals, blocksWith0StructuralsFlipped,
                blocksWith1Structural, blocksWith1StructuralFlipped,
                blocksWith8Structurals, blocksWith8StructuralsFlipped,
                blocksWith16Structurals, blocksWith16StructuralsFlipped);
    }
}