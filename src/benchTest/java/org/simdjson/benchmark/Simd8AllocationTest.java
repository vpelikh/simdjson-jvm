package org.simdjson.benchmark;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.junit.jupiter.api.Test;
import org.simdjson.vector.Simd8;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.management.ManagementFactory;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks in the allocation finding: the {@code Simd8} wrapper allocates one object per operation,
 * while the equivalent raw {@code ByteVector} chain allocates nothing.
 *
 * <p>These assertions are the regression guard for the de-allocation work: if a future change lets
 * escape analysis scalarize {@code Simd8}, the raw path stays at zero and the wrapper path drops,
 * which is the signal that the wrapper is no longer needed.
 */
class Simd8AllocationTest {

    private static final VectorSpecies<Byte> SP = ByteVector.SPECIES_PREFERRED;
    private static volatile long sink;

    @Test
    void rawByteVectorChainDoesNotAllocate() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(256);
            for (int i = 0; i < 256; i++) {
                seg.set(ValueLayout.JAVA_BYTE, i, (byte) (i * 7));
            }
            ByteVector a = ByteVector.fromMemorySegment(SP, seg, 0, ByteOrder.nativeOrder());
            ByteVector b = ByteVector.fromMemorySegment(SP, seg, 64, ByteOrder.nativeOrder());
            ByteVector table = Simd8.lookupTable(new int[]{' ', 100, 100, 100, 17, 100, 113, 2, 100, '\t', '\n', 112, 100, '\r', 100, 100});

            double allocated = allocatedPerOp(() ->
                    sink += a.or(b).eq((byte) 1).anyTrue() ? 1 : 0, 2_000_000);
            assertTrue(allocated <= 1.0,
                    "raw ByteVector chain must not allocate, got " + allocated + " B/op");

            double rearrangeAllocated = allocatedPerOp(() ->
                    sink += table.rearrange(a.and((byte) 15).toShuffle()).eq((byte) 1).anyTrue() ? 1 : 0, 2_000_000);
            assertTrue(rearrangeAllocated <= 1.0,
                    "raw rearrange chain must not allocate, got " + rearrangeAllocated + " B/op");
        }
    }

    @Test
    void simd8WrapperAllocatesPerOperation() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(256);
            for (int i = 0; i < 256; i++) {
                seg.set(ValueLayout.JAVA_BYTE, i, (byte) (i * 7));
            }
            Simd8 a = Simd8.load(seg, 0);
            Simd8 b = Simd8.load(seg, 64);

            double allocated = allocatedPerOp(() -> sink += a.or(b).anyBitSet() ? 1 : 0, 2_000_000);
            // One Simd8 object per operation (32 B with 16-byte vectors, larger on wider hosts).
            assertTrue(allocated >= 16.0,
                    "Simd8.or must still allocate its result wrapper, got " + allocated + " B/op");
        }
    }

    /**
     * The de-allocated classification chain must produce the same masks as the wrapper chain
     * (0 mismatches over the whole input). This is the correctness guard for the refactor.
     */
    @Test
    void deallocatedClassificationMatchesWrapper() {
        byte[] data = new byte[64 * 32];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (",:[]{} \t\n\r\"\\abc123".charAt(i % 17));
        }
        int[] arm64Op = {0xff, 0, ',', ':', 0, '[', ']', '{', '}', 0, 0, 0, 0, 0, 0, 0};
        int[] ws = {' ', 100, 100, 100, 17, 100, 113, 2, 100, '\t', '\n', 112, 100, '\r', 100, 100};
        ByteVector opTable = Simd8.lookupTable(arm64Op);
        ByteVector wsTable = Simd8.lookupTable(ws);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(data.length + 64L);
            MemorySegment.copy(data, 0, seg, ValueLayout.JAVA_BYTE, 0, data.length);
            int chunks = 64 / SP.length();
            long[] out = new long[2];

            for (int block = 0; block < data.length / 64; block++) {
                long offset = (long) block * 64;
                deallocated(seg, offset, opTable, wsTable, out, chunks);
                long deallocMask = out[0] ^ out[1];
                long wrappedMask = wrapped(seg, offset, opTable, wsTable, chunks);
                assertTrue(deallocMask == wrappedMask,
                        "mask mismatch at block " + block + ": 0x" + Long.toHexString(deallocMask)
                                + " vs 0x" + Long.toHexString(wrappedMask));
            }
        }
    }

    private static void deallocated(MemorySegment seg, long off, ByteVector opTable,
                                    ByteVector wsTable, long[] out, int chunks) {
        int vlen = SP.length();
        long wsMask = 0;
        long opMask = 0;
        for (int i = 0; i < chunks; i++) {
            ByteVector chunk = ByteVector.fromMemorySegment(SP, seg, off + (long) i * vlen,
                    ByteOrder.nativeOrder());
            ByteVector index = chunk.add((byte) 3)
                    .lanewise(VectorOperators.LSHR, (byte) 4).and((byte) 15);
            long opChunk = opTable.rearrange(index.toShuffle()).eq(chunk).toLong();
            long wsChunk = wsTable.rearrange(chunk.and((byte) 15).toShuffle()).eq(chunk).toLong();
            wsMask |= wsChunk << (i * vlen);
            opMask |= opChunk << (i * vlen);
        }
        out[0] = wsMask;
        out[1] = opMask;
    }

    private static long wrapped(MemorySegment seg, long off, ByteVector opTable,
                                ByteVector wsTable, int chunks) {
        int vlen = SP.length();
        long ws = 0;
        long op = 0;
        for (int i = 0; i < chunks; i++) {
            Simd8 chunk = Simd8.load(seg, off + (long) i * vlen);
            Simd8 index = chunk.wrappingAdd(Simd8.splat(3));
            long opChunk = index.lookup16HighNibble(opTable).eqToBitmask(chunk);
            long wsChunk = chunk.lookup16(wsTable).eqToBitmask(chunk);
            ws |= wsChunk << (i * vlen);
            op |= opChunk << (i * vlen);
        }
        return ws ^ op;
    }

    private static double allocatedPerOp(Runnable r, int n) {
        for (int i = 0; i < 1_000_000; i++) {
            r.run();
        }
        long before = allocated();
        for (int i = 0; i < n; i++) {
            r.run();
        }
        return (allocated() - before) / (double) n;
    }

    private static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean())
                .getCurrentThreadAllocatedBytes();
    }
}