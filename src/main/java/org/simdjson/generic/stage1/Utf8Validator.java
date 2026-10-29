package org.simdjson.generic.stage1;

import org.simdjson.vector.Simd8x64;

import java.lang.foreign.MemorySegment;

/**
 * Validates that a string is actual UTF-8, using the lookup4 algorithm.
 *
 * <p>Hybrid of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::generic_validate_utf8}
 * ({@code src/generic/stage1/utf8_validator.h}): it walks the input in 64-byte blocks with
 * {@link BufBlockReader}; pure-ASCII blocks are skipped via the SIMD reduction, and non-ASCII
 * blocks are validated by the scalar {@link ScalarUtf8} scanner (faster than lookup4 here).
 */
public final class Utf8Validator {

    private static final int STEP_SIZE = 64;

    private Utf8Validator() {
        // no instantiation
    }

    /**
     * Validate the UTF-8 encoding of {@code input[0, length)}.
     *
     * <p>Hybrid, matching stage 1: a 64-byte block that is pure ASCII needs no work (detected by
     * the SIMD reduction); a non-ASCII block is validated by the scalar scanner, which is faster
     * than the SIMD lookup4 kernel on this hardware. Purely-ASCII input therefore stays on the
     * SIMD fast path, while non-ASCII input avoids the (slower) lookup4 validation.
     *
     * @param input  the input buffer (readable for {@code length} bytes plus padding)
     * @param length the number of meaningful bytes
     * @return {@code true} if the input is valid UTF-8
     */
    public static boolean validateUtf8(MemorySegment input, long length) {
        BufBlockReader reader = new BufBlockReader(input, length, STEP_SIZE);
        Simd8x64 block = Simd8x64.allocate();
        ScalarUtf8 scalar = new ScalarUtf8();
        byte[] scratch = new byte[STEP_SIZE];
        MemorySegment scratchSeg = MemorySegment.ofArray(scratch);
        while (reader.hasFullBlock()) {
            block.loadInto(reader.buf(), reader.blockOffset());
            validateBlock(block, reader.buf(), reader.blockOffset(), scalar, scratch, scratchSeg);
            reader.advance();
        }
        MemorySegment tail = MemorySegment.ofArray(new byte[STEP_SIZE]);
        reader.getRemainder(tail);
        block.loadInto(tail, 0);
        validateBlock(block, tail, 0, scalar, scratch, scratchSeg);
        // Any incomplete multi-byte sequence at EOF is an error.
        return !scalar.hasError() && !scalar.incomplete();
    }

    /** ASCII-skip + scalar-validate one 64-byte block. */
    private static void validateBlock(Simd8x64 block, MemorySegment buf, long offset,
                                      ScalarUtf8 scalar, byte[] scratch, MemorySegment scratchSeg) {
        if (block.isAscii()) {
            return;
        }
        MemorySegment.copy(buf, offset, scratchSeg, 0, STEP_SIZE);
        for (int j = 0; j < STEP_SIZE; j++) {
            scalar.next(scratch[j] & 0xff);
        }
    }
}