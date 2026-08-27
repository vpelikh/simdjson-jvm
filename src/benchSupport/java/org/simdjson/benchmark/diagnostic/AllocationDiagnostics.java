package org.simdjson.benchmark.diagnostic;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.vector.Simd8;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.management.ManagementFactory;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * Reproducible allocation diagnostics for the {@code Simd8} wrapper overhead.
 *
 * <p>Profiling the parse hot path showed the port allocates ~20-28x the input size per parse,
 * dominated by the Vector API path. This tool isolates the cause: {@code Simd8} is an immutable
 * wrapper around {@link ByteVector}, and every operation constructs a new instance that the JIT's
 * escape analysis does not scalarize, whereas the equivalent raw {@code ByteVector} chain allocates
 * nothing.
 *
 * <p>It measures, per operation, the allocated bytes from
 * {@link com.sun.management.ThreadMXBean#getCurrentThreadAllocatedBytes()}, and runs a realistic
 * stage-1 classification chain both through the wrapper and de-allocated, comparing time, allocation
 * and (for the kernel) output equality.
 *
 * <p>Run:
 * <pre>
 *   java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
 *        -cp build/libs/simdjson-java-jmh.jar \
 *        org.simdjson.benchmark.diagnostic.AllocationDiagnostics [file] [iterations]
 * </pre>
 */
public final class AllocationDiagnostics {

    private static final VectorSpecies<Byte> SP = ByteVector.SPECIES_PREFERRED;
    private static final int VLEN = SP.length();
    private static final int BLOCK = 64;
    private static final int NUM_CHUNKS = BLOCK / VLEN;

    // The tables from JsonCharacterBlock (haswell whitespace, arm64 operators).
    private static final int[] WS_TABLE =
            {' ', 100, 100, 100, 17, 100, 113, 2, 100, '\t', '\n', 112, 100, '\r', 100, 100};
    private static final int[] ARM64_OP_TABLE =
            {0xff, 0, ',', ':', 0, '[', ']', '{', '}', 0, 0, 0, 0, 0, 0, 0};

    private static volatile long sink;

    private AllocationDiagnostics() {
        // entry point / utility
    }

    public static void main(String[] args) throws Exception {
        String file = args.length > 0 ? args[0] : BenchmarkData.TWITTER_JSON;
        int iterations = args.length > 1 ? Integer.parseInt(args[1]) : 2000;

        System.out.println("vector width: " + VLEN + " bytes/lane-group, "
                + NUM_CHUNKS + " chunks per 64-byte block");
        System.out.println();

        measurePerOpAllocation();
        System.out.println();

        byte[] data = BenchmarkData.loadBytes(file);
        measureKernel(data, iterations);
    }

    /** Per-operation allocation: raw {@code ByteVector} vs the {@code Simd8} wrapper. */
    private static void measurePerOpAllocation() throws Exception {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(256);
            for (int i = 0; i < 256; i++) {
                seg.set(ValueLayout.JAVA_BYTE, i, (byte) (i * 7));
            }
            final Simd8 v = Simd8.load(seg, 0);
            final Simd8 w = Simd8.load(seg, 64);
            final ByteVector bv = ByteVector.fromMemorySegment(SP, seg, 0, ByteOrder.nativeOrder());
            final ByteVector bw = ByteVector.fromMemorySegment(SP, seg, 64, ByteOrder.nativeOrder());
            final ByteVector table = Simd8.lookupTable(WS_TABLE);
            final int n = 3_000_000;

            System.out.println("== allocation per operation (bytes/op) ==");
            System.out.printf(Locale.ROOT, "  raw ByteVector.or                  : %8.1f%n",
                    allocatedPerOp(() -> sink += bv.or(bw).eq((byte) 1).anyTrue() ? 1 : 0, n));
            System.out.printf(Locale.ROOT, "  raw ByteVector.rearrange(shuffle)  : %8.1f%n",
                    allocatedPerOp(() -> sink += table.rearrange(bv.and((byte) 15).toShuffle()).eq((byte) 1).anyTrue() ? 1 : 0, n));
            System.out.printf(Locale.ROOT, "  Simd8.or + anyBitSet               : %8.1f%n",
                    allocatedPerOp(() -> sink += v.or(w).anyBitSet() ? 1 : 0, n));
            System.out.printf(Locale.ROOT, "  Simd8.or + and + anyBitSet         : %8.1f%n",
                    allocatedPerOp(() -> sink += v.or(w).and(v).anyBitSet() ? 1 : 0, n));
            System.out.printf(Locale.ROOT, "  Simd8.prev + anyBitSet             : %8.1f%n",
                    allocatedPerOp(() -> sink += v.prev(1, w).anyBitSet() ? 1 : 0, n));
            System.out.printf(Locale.ROOT, "  Simd8.lookup16 + anyBitSet         : %8.1f%n",
                    allocatedPerOp(() -> sink += v.lookup16(table).anyBitSet() ? 1 : 0, n));
        }
    }

    /** Time and allocation for the classification chain, wrapper vs de-allocated, plus equality. */
    private static void measureKernel(byte[] data, int iterations) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(data.length + (long) BLOCK);
            MemorySegment.copy(data, 0, seg, ValueLayout.JAVA_BYTE, 0, data.length);
            int blocks = data.length / BLOCK;

            ByteVector opTable = Simd8.lookupTable(ARM64_OP_TABLE);
            ByteVector wsTable = Simd8.lookupTable(WS_TABLE);
            long[] out = new long[2];

            long mismatches = 0;
            for (int b = 0; b < blocks; b++) {
                deallocatedClassify(seg, (long) b * BLOCK, opTable, wsTable, out);
                long expected = wrappedClassify(seg, (long) b * BLOCK, opTable, wsTable);
                if ((out[0] ^ out[1]) != expected) {
                    mismatches++;
                }
            }
            System.out.println("== classification kernel ==");
            System.out.println("  mask mismatches: " + mismatches + " / " + blocks
                    + (mismatches == 0 ? "  (bit-identical)" : "  (DIFFERENT!)"));
            System.out.println();

            double wrappedNs = timePerBlock(() -> {
                for (int b = 0; b < blocks; b++) {
                    sink += wrappedClassify(seg, (long) b * BLOCK, opTable, wsTable);
                }
            }, iterations, blocks);
            long wrappedBytes = allocatedPerBlock(() -> {
                for (int b = 0; b < blocks; b++) {
                    sink += wrappedClassify(seg, (long) b * BLOCK, opTable, wsTable);
                }
            }, iterations, blocks);

            double deallocNs = timePerBlock(() -> {
                for (int b = 0; b < blocks; b++) {
                    deallocatedClassify(seg, (long) b * BLOCK, opTable, wsTable, out);
                    sink += out[0] ^ out[1];
                }
            }, iterations, blocks);
            long deallocBytes = allocatedPerBlock(() -> {
                for (int b = 0; b < blocks; b++) {
                    deallocatedClassify(seg, (long) b * BLOCK, opTable, wsTable, out);
                    sink += out[0] ^ out[1];
                }
            }, iterations, blocks);

            System.out.printf(Locale.ROOT, "  Simd8 wrapper   : %6.2f ns/block  %8.1f B/block%n",
                    wrappedNs, (double) wrappedBytes);
            System.out.printf(Locale.ROOT, "  de-allocated    : %6.2f ns/block  %8.1f B/block%n",
                    deallocNs, (double) deallocBytes);
            if (deallocNs > 0) {
                System.out.printf(Locale.ROOT, "  speedup         : %.2fx%n", wrappedNs / deallocNs);
            }
        }
    }

    /** arm64 classification (wrappingAdd → lookup16HighNibble → eq) with raw {@code ByteVector}. */
    private static void deallocatedClassify(MemorySegment seg, long off, ByteVector opTable,
                                            ByteVector wsTable, long[] out) {
        long wsMask = 0;
        long opMask = 0;
        for (int i = 0; i < NUM_CHUNKS; i++) {
            ByteVector chunk = ByteVector.fromMemorySegment(SP, seg, off + (long) i * VLEN,
                    ByteOrder.nativeOrder());
            ByteVector index = chunk.add((byte) 3)
                    .lanewise(VectorOperators.LSHR, (byte) 4).and((byte) 15);
            ByteVector opLookup = opTable.rearrange(index.toShuffle());
            long opChunk = opLookup.eq(chunk).toLong();
            ByteVector wsLookup = wsTable.rearrange(chunk.and((byte) 15).toShuffle());
            long wsChunk = wsLookup.eq(chunk).toLong();
            wsMask |= wsChunk << (i * VLEN);
            opMask |= opChunk << (i * VLEN);
        }
        out[0] = wsMask;
        out[1] = opMask;
    }

    /** The same classification through the current {@code Simd8} wrapper. */
    private static long wrappedClassify(MemorySegment seg, long off, ByteVector opTable,
                                        ByteVector wsTable) {
        long ws = 0;
        long op = 0;
        for (int i = 0; i < NUM_CHUNKS; i++) {
            Simd8 chunk = Simd8.load(seg, off + (long) i * VLEN);
            Simd8 index = chunk.wrappingAdd(Simd8.splat(3));
            Simd8 opLookup = index.lookup16HighNibble(opTable);
            long opChunk = opLookup.eqToBitmask(chunk);
            Simd8 wsLookup = chunk.lookup16(wsTable);
            long wsChunk = wsLookup.eqToBitmask(chunk);
            ws |= wsChunk << (i * VLEN);
            op |= opChunk << (i * VLEN);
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

    private static double timePerBlock(Runnable r, int iterations, int blocks) {
        for (int w = 0; w < 30; w++) {
            r.run();
        }
        long t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            r.run();
        }
        long t1 = System.nanoTime();
        return (t1 - t0) / ((double) iterations * blocks);
    }

    private static long allocatedPerBlock(Runnable r, int iterations, int blocks) {
        for (int w = 0; w < 30; w++) {
            r.run();
        }
        long before = allocated();
        for (int i = 0; i < iterations; i++) {
            r.run();
        }
        return (allocated() - before) / (long) iterations / blocks;
    }

    private static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean())
                .getCurrentThreadAllocatedBytes();
    }
}