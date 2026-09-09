package org.simdjson.vector;

import org.junit.jupiter.api.Test;

import jdk.incubator.vector.ByteVector;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the {@link Simd8x64} 64-byte block aggregate: load/store of a full block,
 * the adaptive chunk count, {@code reduce_or}, the concatenated {@code to_bitmask}, and
 * the per-block comparison predicates ({@code eq}/{@code lteq}).
 *
 * <p>Tests assert per-byte bitmask semantics over the whole 64-byte block, matching the
 * C++ {@code simd8x64<uint8_t>} contract. Interpreted byte values are unsigned
 * ({@code 0..255}).
 */
class Simd8x64Test {

    private static int byteAt(Simd8x64 block, int i) {
        MemorySegment out = MemorySegment.ofArray(new byte[Simd8x64.BLOCK_SIZE]);
        block.store(out, 0);
        return out.get(ValueLayout.JAVA_BYTE, i) & 0xFF;
    }

    /** A 64-byte pattern where byte {@code i} carries the low byte of {@code i}. */
    private static MemorySegment pattern() {
        byte[] data = new byte[Simd8x64.BLOCK_SIZE];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }
        return MemorySegment.ofArray(data);
    }

    @Test
    void blockSizeIs64AndChunkCountAdapts() {
        assertEquals(64, Simd8x64.BLOCK_SIZE);
        // NUM_CHUNKS mirrors C++: 64 / sizeof(simd8) — 4 on a 16-byte (128-bit) species,
        // 2 on 32-byte (256-bit), 1 on 64-byte (512-bit).
        assertEquals(64 / Simd8.SIZE, Simd8x64.NUM_CHUNKS);
        assertTrue(Simd8x64.NUM_CHUNKS >= 1);
    }

    @Test
    void blockCoversAllLanesAcrossAvailableSpecies() {
        // The block algorithm is species-independent: for each usable lane width the
        // chunk count must tile the full 64-byte block with no byte left over.
        int[] widths = {ByteVector.SPECIES_128.length(),
                ByteVector.SPECIES_256.length(),
                ByteVector.SPECIES_512.length()};
        for (int width : widths) {
            assertEquals(0, Simd8x64.BLOCK_SIZE % width,
                    "64-byte block must be divisible by width " + width);
            int numChunks = Simd8x64.BLOCK_SIZE / width;
            assertEquals(Simd8x64.BLOCK_SIZE, numChunks * width,
                    "chunks must tile the whole block at width " + width);
            assertTrue(numChunks >= 1);
        }
    }

    @Test
    void loadStoreRoundTripPreservesAllBytes() {
        Simd8x64 block = Simd8x64.load(pattern(), 0);
        for (int i = 0; i < Simd8x64.BLOCK_SIZE; i++) {
            assertEquals(i & 0xFF, byteAt(block, i));
        }
    }

    @Test
    void loadFromOffsetReadsSubRange() {
        // Put the 64-byte pattern at offset 8 of a larger segment.
        byte[] big = new byte[Simd8x64.BLOCK_SIZE + 16];
        MemorySegment bigSeg = MemorySegment.ofArray(big);
        MemorySegment src = pattern();
        for (int i = 0; i < Simd8x64.BLOCK_SIZE; i++) {
            bigSeg.set(ValueLayout.JAVA_BYTE, 8 + i, src.get(ValueLayout.JAVA_BYTE, i));
        }
        Simd8x64 block = Simd8x64.load(bigSeg, 8);
        for (int i = 0; i < Simd8x64.BLOCK_SIZE; i++) {
            assertEquals(i & 0xFF, byteAt(block, i));
        }
    }

    @Test
    void ofRejectsWrongChunkCount() {
        // NUM_CHUNKS is host-dependent (64 / preferred lane width): 4 on a 128-bit species,
        // 2 on 256-bit, 1 on 512-bit. A fixed single chunk is therefore not always wrong, so
        // build a definitely-wrong array one element past the expected count.
        ByteVector[] tooMany = new ByteVector[Simd8x64.NUM_CHUNKS + 1];
        java.util.Arrays.fill(tooMany, Simd8.splat(1));
        assertThrows(IllegalArgumentException.class, () -> Simd8x64.of(tooMany));
        assertThrows(NullPointerException.class, () -> Simd8x64.of((ByteVector[]) null));
    }

    @Test
    void chunkAccessorReturnsChunkAtBlockGroup() {
        Simd8x64 block = Simd8x64.load(pattern(), 0);
        // chunk i covers bytes [i*Simd8.SIZE, (i+1)*Simd8.SIZE).
        for (int c = 0; c < Simd8x64.NUM_CHUNKS; c++) {
            ByteVector chunk = block.chunk(c);
            assertEquals(c * Simd8.SIZE & 0xFF, byteAtChunk(chunk, 0));
        }
        assertThrows(IndexOutOfBoundsException.class, () -> block.chunk(Simd8x64.NUM_CHUNKS));
    }

    private static int byteAtChunk(ByteVector chunk, int i) {
        MemorySegment out = MemorySegment.ofArray(new byte[Simd8.SIZE]);
        Simd8.store(chunk, out, 0);
        return out.get(ValueLayout.JAVA_BYTE, i) & 0xFF;
    }

    @Test
    void allBitsSetAndAnyBitSet() {
        assertTrue(Simd8x64.load(pattern(), 0).anyBitSet());
        assertTrue(!Simd8x64.load(pattern(), 0).allBitsSet());

        // A block of all 0xFF bytes: both true; all-zero: both false.
        byte[] ones = new byte[Simd8x64.BLOCK_SIZE];
        java.util.Arrays.fill(ones, (byte) 0xFF);
        Simd8x64 allOnes = Simd8x64.load(MemorySegment.ofArray(ones), 0);
        assertTrue(allOnes.allBitsSet());
        assertTrue(allOnes.anyBitSet());

        byte[] zeros = new byte[Simd8x64.BLOCK_SIZE];
        Simd8x64 allZeros = Simd8x64.load(MemorySegment.ofArray(zeros), 0);
        assertTrue(!allZeros.allBitsSet());
        assertTrue(!allZeros.anyBitSet());
    }

    @Test
    void reduceOrCombinesAllChunks() {
        // Put 0x80 in exactly one byte far into the block; reduce_or must surface it.
        byte[] data = new byte[Simd8x64.BLOCK_SIZE];
        data[Simd8x64.BLOCK_SIZE - 1] = (byte) 0x80;
        Simd8x64 block = Simd8x64.load(MemorySegment.ofArray(data), 0);
        ByteVector reduced = block.reduceOr();
        // The high bit of the last chunk's last lane is set.
        assertTrue(Simd8.anyBitSet(reduced));
        // reduce_or of all-zero is zero.
        Simd8x64 zeros = Simd8x64.load(MemorySegment.ofArray(new byte[Simd8x64.BLOCK_SIZE]), 0);
        assertTrue(!Simd8.anyBitSet(zeros.reduceOr()));
    }

    @Test
    void toBitmaskConcatenatesChunkMasks() {
        // Set the high bit only in byte 3 of the block.
        byte[] data = new byte[Simd8x64.BLOCK_SIZE];
        data[3] = (byte) 0x80;
        Simd8x64 block = Simd8x64.load(MemorySegment.ofArray(data), 0);
        assertEquals(1L << 3, block.toBitmask());

        // High bit in every byte -> all 64 bits set.
        byte[] ones = new byte[Simd8x64.BLOCK_SIZE];
        java.util.Arrays.fill(ones, (byte) 0x80);
        assertEquals(-1L, Simd8x64.load(MemorySegment.ofArray(ones), 0).toBitmask());

        // No high bits -> zero.
        assertEquals(0L, Simd8x64.load(pattern(), 0).toBitmask());
    }

    @Test
    void bitOrAppliesSplatToEveryChunk() {
        byte[] data = new byte[Simd8x64.BLOCK_SIZE];
        // low nibble per index, high nibble zero
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i & 0x0F);
        }
        Simd8x64 block = Simd8x64.load(MemorySegment.ofArray(data), 0).bitOr(Simd8.splat(0x80));
        for (int i = 0; i < Simd8x64.BLOCK_SIZE; i++) {
            assertEquals((i & 0x0F) | 0x80, byteAt(block, i));
        }
    }

    @Test
    void eqScalarMarksOnlyMatchingBytes() {
        byte[] data = new byte[Simd8x64.BLOCK_SIZE];
        // Equal to 7 only at indices 7 and 37 (spanning chunk boundaries).
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }
        data[7] = 7;
        data[37] = 7;
        Simd8x64 block = Simd8x64.load(MemorySegment.ofArray(data), 0);
        long eq = block.eq(Simd8.splat(7));
        assertEquals((1L << 7) | (1L << 37), eq);
    }

    @Test
    void eqBlockMarksEqualBytes() {
        byte[] a = new byte[Simd8x64.BLOCK_SIZE];
        byte[] b = new byte[Simd8x64.BLOCK_SIZE];
        for (int i = 0; i < Simd8x64.BLOCK_SIZE; i++) {
            a[i] = (byte) i;
            b[i] = (byte) (i % 2 == 0 ? i : 0); // even indices match a, odd differ
        }
        Simd8x64 blockA = Simd8x64.load(MemorySegment.ofArray(a), 0);
        Simd8x64 blockB = Simd8x64.load(MemorySegment.ofArray(b), 0);
        long eq = blockA.eq(blockB);
        // Even indices match (0,2,4,...); odd indices differ.
        long expected = 0;
        for (int i = 0; i < Simd8x64.BLOCK_SIZE; i++) {
            if (i % 2 == 0) {
                expected |= (1L << i);
            }
        }
        assertEquals(expected, eq);
    }

    @Test
    void lteqScalarUsesUnsignedComparison() {
        // byte value 200 (0xC8) is -56 signed; as unsigned it must be > 100.
        byte[] data = new byte[Simd8x64.BLOCK_SIZE];
        java.util.Arrays.fill(data, (byte) 200);
        Simd8x64 block = Simd8x64.load(MemorySegment.ofArray(data), 0);

        // 200 <= 100 is false everywhere (unsigned).
        assertEquals(0, block.lteq(100));
        // 200 <= 200 is true everywhere.
        assertEquals(-1L, block.lteq(200));
        // 200 <= 250 is true everywhere.
        assertEquals(-1L, block.lteq(250));

        // A mixed block: 200 for even bytes, 50 for odd bytes.
        byte[] mixed = new byte[Simd8x64.BLOCK_SIZE];
        for (int i = 0; i < mixed.length; i++) {
            mixed[i] = (byte) (i % 2 == 0 ? 200 : 50);
        }
        Simd8x64 mixedBlock = Simd8x64.load(MemorySegment.ofArray(mixed), 0);
        // 50 <= 100 true, 200 <= 100 false.
        long expected = 0;
        for (int i = 0; i < Simd8x64.BLOCK_SIZE; i++) {
            if (i % 2 == 1) {
                expected |= (1L << i);
            }
        }
        assertEquals(expected, mixedBlock.lteq(100));
    }
}