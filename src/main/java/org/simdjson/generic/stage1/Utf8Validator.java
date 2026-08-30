package org.simdjson.generic.stage1;

import org.simdjson.vector.Simd8x64;

import java.lang.foreign.MemorySegment;

/**
 * Validates that a string is actual UTF-8, using the lookup4 algorithm.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage1::generic_validate_utf8}
 * ({@code src/generic/stage1/utf8_validator.h}). It walks the input in 64-byte blocks with
 * {@link BufBlockReader}, feeding each through {@link Utf8Lookup4}, then checking EOF.
 */
public final class Utf8Validator {

    private static final int STEP_SIZE = 64;

    private Utf8Validator() {
        // no instantiation
    }

    /**
     * Validate the UTF-8 encoding of {@code input[0, length)}.
     *
     * @param input  the input buffer (readable for {@code length} bytes plus padding)
     * @param length the number of meaningful bytes
     * @return {@code true} if the input is valid UTF-8
     */
    public static boolean validateUtf8(MemorySegment input, long length) {
        Utf8Lookup4 checker = new Utf8Lookup4();
        BufBlockReader reader = new BufBlockReader(input, length, STEP_SIZE);
        Simd8x64 block = Simd8x64.allocate();
        while (reader.hasFullBlock()) {
            block.loadInto(reader.buf(), reader.blockOffset());
            checker.checkNextInput(block);
            reader.advance();
        }
        MemorySegment tail = MemorySegment.ofArray(new byte[STEP_SIZE]);
        reader.getRemainder(tail);
        block.loadInto(tail, 0);
        checker.checkNextInput(block);
        checker.checkEof();
        return !checker.hasErrors();
    }
}