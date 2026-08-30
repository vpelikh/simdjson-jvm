package org.simdjson.generic.stage1;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.vector.Simd8x64;

import java.lang.foreign.MemorySegment;

/**
 * Remove insignificant whitespace from a JSON document without parsing it.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::json_minifier}
 * ({@code c++/src/generic/stage1/json_minifier.h}). It sweeps the input in 64-byte blocks
 * with a {@link BufBlockReader}, classifies/walks strings and scalars with a
 * {@link JsonScanner}, and compresses each block by dropping the whitespace bitset
 * ({@code block.whitespace()}, which is already aware of whether a byte lies inside a
 * string), writing the surviving bytes contiguously to the output.
 *
 * <p>The {@code step<64>} specialization is used, matching {@code JsonStructuralIndexer}'s
 * {@code STEP_SIZE} and the westmere/haswell/arm64 kernels.
 *
 * <p>Like the C++ minifier this does <em>not</em> validate the JSON structure; a string that
 * is left unclosed is reported as {@link ErrorCode#UNCLOSED_STRING} (via
 * {@link SimdjsonError}), mirroring {@code scanner.finish()}.
 */
public final class JsonMinifier {

    /** The block size (bytes per step); the {@code step<64>} specialization. */
    public static final int STEP_SIZE = 64;

    private final JsonScanner scanner = new JsonScanner();

    /** A single reusable block, reloaded in place for every 64-byte step. */
    private final Simd8x64 in = Simd8x64.allocate();

    /** The output segment being written, or {@code null} while processing a local remainder block. */
    private MemorySegment output;

    /** The current write offset into {@link #output}. */
    private long outputPos;

    private JsonMinifier() {
    }

    /**
     * Minify the JSON document in {@code buf} (of length {@code len}) into {@code dst}.
     *
     * @param buf the input JSON (readable for {@code len} bytes plus padding)
     * @param len the number of meaningful bytes
     * @param dst the output segment, writable for up to {@code len + SIMDJSON_PADDING} bytes
     * @return the number of bytes written to {@code dst}
     * @throws SimdjsonError if a string is left unclosed
     */
    public static long minify(MemorySegment buf, long len, MemorySegment dst) {
        BufBlockReader reader = new BufBlockReader(buf, len, STEP_SIZE);
        JsonMinifier minifier = new JsonMinifier();
        minifier.output = dst;
        minifier.outputPos = 0;

        // Index every full block directly into the output.
        while (reader.hasFullBlock()) {
            minifier.step(reader.buf(), reader.blockOffset());
            reader.advance();
        }

        // The last (remainder) block is padded with spaces; process it into a local buffer
        // so the padded spaces cannot be mistaken for input that must be written out.
        MemorySegment remainder = MemorySegment.ofArray(new byte[STEP_SIZE]);
        long remainingBytes = reader.getRemainder(remainder);
        if (remainingBytes > 0) {
            // We do not want to write directly to the output stream. Rather, we write to a
            // local buffer (for safety).
            MemorySegment outBlock = MemorySegment.ofArray(new byte[STEP_SIZE]);
            long guardedDst = minifier.outputPos;
            minifier.output = outBlock;
            minifier.outputPos = 0;
            minifier.step(remainder, 0);
            long toWrite = minifier.outputPos;
            // In some cases, we could be enticed to consider the padded spaces as part of the
            // string. This is fine as long as we do not write more than we consumed.
            if (toWrite > remainingBytes) {
                toWrite = remainingBytes;
            }
            MemorySegment.copy(outBlock, 0, dst, guardedDst, toWrite);
            minifier.output = dst;
            minifier.outputPos = guardedDst + toWrite;
        }

        if (minifier.scanner.finishUnclosed()) {
            throw new SimdjsonError(ErrorCode.UNCLOSED_STRING);
        }
        return minifier.outputPos;
    }

    /**
     * Scan one 64-byte block and compress the non-whitespace bytes into the output.
     *
     * <p>Port of {@code json_minifier::step<64>} ({@code json_minifier.h}).
     */
    private void step(MemorySegment block, long offset) {
        in.loadInto(block, offset);
        JsonBlock theBlock = scanner.next(in);
        next(in, theBlock);
    }

    /**
     * Compress the block, keeping everything that is not insignificant whitespace.
     *
     * <p>Port of {@code json_minifier::next(const simd8x64&, const json_block&)}:
     * {@code mask = block.whitespace(); dst += in.compress(mask, dst);}.
     */
    private void next(Simd8x64 in, JsonBlock block) {
        long mask = block.whitespace();
        outputPos += in.compress(mask, output, outputPos);
    }
}