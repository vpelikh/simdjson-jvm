package org.simdjson.generic.stage1;



import org.simdjson.internal.SimdArchitecture;
import org.simdjson.vector.Simd8;
import org.simdjson.vector.Simd8x64;

import jdk.incubator.vector.ByteVector;

/**
 * Classify a 64-byte block of JSON into whitespace, operator (structural) and scalar masks.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::json_character_block}
 * ({@code src/generic/json_character_block.h}). The C++ type declares {@code classify} (the
 * SIMD classifier) and implements it per-kernel. This Java type provides the SIMD
 * {@link #classify(Simd8x64)} implementation.
 *
 * <p><em>Structural</em> characters (operators) are {@code , : [ ] &#123; &#125;}; whitespace is
 * {@code space \t \n \r}. Everything else is a <em>scalar</em>.
 */
public record JsonCharacterBlock(long whitespace, long op) {

    /**
     * Create a classified character block.
     *
     * @param whitespace all JSON whitespace in the block (one bit per byte,
     *        {@code space \t \n \r})
     * @param op the structural operators in the block (one bit per byte:
     *        {@code , : [ ] &#123; &#125;})
     */
    public JsonCharacterBlock {
    }

    /** Everything that is not an operator or whitespace (one bit per byte). */
    public long scalar() {
        return ~(op | whitespace);
    }

    /**
     * Classify a block using the SIMD path for the current target architecture.
     *
     * <p>Whitespace and operator masks are produced per the selected architecture's kernel;
     * see {@link #classifyHaswell(Simd8x64)} and {@link #classifyArm64(Simd8x64)}.
     *
     * @param in the 64-byte block
     * @return the classified block
     */
    public static JsonCharacterBlock classify(Simd8x64 in) {
        return SimdArchitecture.isArm64() ? classifyArm64(in) : classifyHaswell(in);
    }

    /**
     * Classify a block using the C++ westmere/{@code haswell} kernel ({@code | 0x20} trick).
     *
     * <p>Whitespace and operators are looked up via 16-entry tables applied to each chunk with
     * {@code lookup_16}; the operator test turns {@code [ } into {@code &#123; } and {@code ]}
     * into {@code &#125;} ({@code | 0x20}) to exploit the uniqueness of the low nibble.
     *
     * @param in the 64-byte block
     * @return the classified block
     */
    static JsonCharacterBlock classifyHaswell(Simd8x64 in) {
        // The approach below computes the whitespace and op masks by per-chunk lookup_16,
        // then OR-ing each chunk's bitmask shifted into the 64-bit aggregate. eq(Simd8x64)
        // would need the operand to be a full 64-byte aggregate, so we do it chunk-by-chunk.
        long whitespaceMask = 0;
        long opMask = 0;
        for (int i = 0; i < Simd8x64.NUM_CHUNKS; i++) {
            ByteVector chunk = in.chunk(i);
            ByteVector wsLookup = Simd8.lookup16(WS_TABLE_VEC, chunk);
            ByteVector opLookup = Simd8.lookup16(OP_TABLE_VEC, chunk);
            ByteVector curlified = Simd8.or(chunk, Simd8.SPLAT_0x20);
            // whitespace: wsLookup lane == original byte
            long wsChunkMask = Simd8.eqToBitmask(wsLookup, chunk);
            // op: curlified lane == opLookup lane
            long opChunkMask = Simd8.eqToBitmask(curlified, opLookup);
            whitespaceMask |= wsChunkMask << (long) i * Simd8.SIZE;
            opMask |= opChunkMask << (long) i * Simd8.SIZE;
        }
        return new JsonCharacterBlock(whitespaceMask, opMask);
    }

    /**
     * Classify a block using the C++ {@code arm64} kernel ({@code vqtbl1q_u8(table, (b+3)>>4)}).
     *
     * <p>Each chunk's operator and whitespace masks are computed per lane as
     * {@code table[(byte + 3) & 0xFF >> 4] == byte}: the {@code +3} is a wrapping byte add,
     * then the high nibble indexes the 16-entry table, and the result is compared to the
     * original byte. The {@code arm64OpTable[0] = 0xFF} sentinel makes a bare {@code 0xFF} byte
     * match as an operator, which the {@code haswell}/{@code westmere} kernel does not.
     *
     * @param in the 64-byte block
     * @return the classified block
     */
    static JsonCharacterBlock classifyArm64(Simd8x64 in) {
        long whitespaceMask = 0;
        long opMask = 0;
        for (int i = 0; i < Simd8x64.NUM_CHUNKS; i++) {
            ByteVector chunk = in.chunk(i);
            // operator: index = (byte + 3) >>> 4 (wrapping byte add, then high-nibble lookup)
            // (arm64 vqtbl1q_u8(op_table, vshrq_n_u8(vaddq_u8(byte, 3), 4))), then op_table[idx]==byte.
            ByteVector index = Simd8.wrappingAdd(chunk, Simd8.SPLAT_3);
            ByteVector opLookup = Simd8.lookup16HighNibble(ARM64_OP_TABLE_VEC, index);
            long opChunkMask = Simd8.eqToBitmask(opLookup, chunk);
            // whitespace: arm64 vqtbx1q_u8(eq(byte,' '), ws_table, byte): uses ws_table[byte&0xf] for
            // byte<16 and (byte==' ') otherwise. ws_table has 0xff at indices 9 (\t), 10 (\n), 13 (\r),
            // so the resulting whitespace set is {space, \t, \n, \r} -- identical to the haswell kernel.
            long wsChunkMask = classifyHaswellWhitespaceChunk(chunk);
            whitespaceMask |= wsChunkMask << (long) i * Simd8.SIZE;
            opMask |= opChunkMask << (long) i * Simd8.SIZE;
        }
        return new JsonCharacterBlock(whitespaceMask, opMask);
    }

    /**
     * Compute one chunk's whitespace bitmask (westmere/haswell table; the arm64 set is identical).
     * Kept tiny and self-contained so that callers holding {@link ByteVector} chunks in locals can
     * keep this consumer inlined and avoid heap-materializing the vector.
     */
    public static long classifyHaswellWhitespaceChunk(ByteVector chunk) {
        ByteVector wsLookup = Simd8.lookup16(WS_TABLE_VEC, chunk);
        return Simd8.eqToBitmask(wsLookup, chunk);
    }

    /** One chunk's haswell-kernel operator bitmask (the {@code | 0x20} low-nibble trick). */
    public static long haswellOpChunk(ByteVector chunk) {
        ByteVector opLookup = Simd8.lookup16(OP_TABLE_VEC, chunk);
        ByteVector curlified = Simd8.or(chunk, Simd8.SPLAT_0x20);
        return Simd8.eqToBitmask(curlified, opLookup);
    }

    /** One chunk's operator bitmask, dispatching to the host's kernel. */
    public static long opChunk(ByteVector chunk) {
        return SimdArchitecture.isArm64() ? arm64OpChunk(chunk) : haswellOpChunk(chunk);
    }

    /** One chunk's arm64-kernel operator bitmask ({@code op_table[(byte+3)>>>4] == byte}). */
    public static long arm64OpChunk(ByteVector chunk) {
        ByteVector index = Simd8.wrappingAdd(chunk, Simd8.SPLAT_3);
        ByteVector opLookup = Simd8.lookup16HighNibble(ARM64_OP_TABLE_VEC, index);
        return Simd8.eqToBitmask(opLookup, chunk);
    }

    /**
     * The 16-entry whitespace lookup table from the C++ {@code haswell}/{@code westmere}
     * {@code classify}.
     */
    private static final int[] HASWELL_WHITESPACE_TABLE = new int[]{
        ' ', 100, 100, 100, 17, 100, 113, 2, 100, '\t', '\n', 112, 100, '\r', 100, 100
    };

    /**
     * The 16-entry operator lookup table from the C++ {@code haswell}/{@code westmere}
     * {@code classify}.
     */
    private static final int[] HASWELL_OP_TABLE = new int[]{
        // , 2C  : 3A  [ 5B  { 7B   ] 5D  } 7D
        0, 0, 0, 0,
        0, 0, 0, 0,
        0, 0, ':', '{', // : = 3A, [ = 5B, { = 7B
        ',', '}', 0, 0  // , = 2C, ] = 5D, } = 7D
    };

    /**
     * The 16-entry operator lookup table from the C++ arm64 {@code classify}.
     */
    private static final int[] ARM64_OP_TABLE = new int[]{
        // 0xFF sentinel at index 0; indexed by (byte+3)>>4.
        0xff, 0, ',', ':', 0, '[', ']', '{', '}', 0, 0, 0, 0, 0, 0, 0
    };

    // Precomputed, vectorized duplicates of the tables above (built once, not per classify call).
    private static final ByteVector WS_TABLE_VEC = Simd8.lookupTable(HASWELL_WHITESPACE_TABLE);
    private static final ByteVector OP_TABLE_VEC = Simd8.lookupTable(HASWELL_OP_TABLE);
    private static final ByteVector ARM64_OP_TABLE_VEC = Simd8.lookupTable(ARM64_OP_TABLE);
}
