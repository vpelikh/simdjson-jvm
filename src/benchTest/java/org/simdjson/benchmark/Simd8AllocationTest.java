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
 * Locks in the allocation finding that motivated the stage-1 de-allocation: the former
 * {@code Simd8} instance wrapper allocated one object per operation, while the equivalent raw
 * {@code ByteVector} chain allocates nothing.
 *
 * <p>After the refactor {@code Simd8} is a static helper surface over {@link ByteVector}, so
 * both the raw chain and the {@code Simd8}-helper chain must now be allocation-free. These
 * assertions are the regression guard: if a future change reintroduces a per-operation object
 * (or lets escape analysis stop scalarizing the chain), the {@code Simd8} helper path stops
 * reporting 0 B/op and this test fails.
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
    void simd8StaticHelpersDoNotAllocate() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(256);
            for (int i = 0; i < 256; i++) {
                seg.set(ValueLayout.JAVA_BYTE, i, (byte) (i * 7));
            }
            ByteVector a = Simd8.load(seg, 0);
            ByteVector b = Simd8.load(seg, 64);
            ByteVector table = Simd8.lookupTable(new int[]{' ', 100, 100, 100, 17, 100, 113, 2, 100, '\t', '\n', 112, 100, '\r', 100, 100});

            double orAllocated = allocatedPerOp(() ->
                    sink += Simd8.anyBitSet(Simd8.or(a, b)) ? 1 : 0, 2_000_000);
            assertTrue(orAllocated <= 1.0,
                    "Simd8.or static helper must not allocate, got " + orAllocated + " B/op");

            double chainAllocated = allocatedPerOp(() ->
                    sink += Simd8.anyBitSet(Simd8.and(Simd8.or(a, b), a)) ? 1 : 0, 2_000_000);
            assertTrue(chainAllocated <= 1.0,
                    "Simd8 2-op chain must not allocate, got " + chainAllocated + " B/op");

            double prevAllocated = allocatedPerOp(() ->
                    sink += Simd8.anyBitSet(Simd8.prev(a, 1, b)) ? 1 : 0, 2_000_000);
            assertTrue(prevAllocated <= 1.0,
                    "Simd8.prev must not allocate, got " + prevAllocated + " B/op");

            double lookupAllocated = allocatedPerOp(() ->
                    sink += Simd8.anyBitSet(Simd8.lookup16(table, a)) ? 1 : 0, 2_000_000);
            assertTrue(lookupAllocated <= 1.0,
                    "Simd8.lookup16 must not allocate, got " + lookupAllocated + " B/op");
        }
    }

    /**
     * The de-allocated classification chain must produce the same masks as the reference chain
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
            ByteVector chunk = Simd8.load(seg, off + (long) i * vlen);
            ByteVector index = Simd8.wrappingAdd(chunk, Simd8.splat(3));
            long opChunk = Simd8.eqToBitmask(Simd8.lookup16HighNibble(opTable, index), chunk);
            long wsChunk = Simd8.eqToBitmask(Simd8.lookup16(wsTable, chunk), chunk);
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