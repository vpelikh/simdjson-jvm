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
 * Reproducible allocation diagnostics for the {@code Simd8} SIMD layer.
 *
 * <p>Profiling the parse hot path originally showed the port allocates ~20-28x the input size per
 * parse, dominated by the Vector API path. The cause was that {@code Simd8} was an immutable
 * <em>instance</em> wrapper around {@link ByteVector}, and every operation constructed a new
 * instance that the JIT's escape analysis did not scalarize, whereas the equivalent raw
 * {@code ByteVector} chain allocates nothing. After the de-allocation refactor {@code Simd8} is a
 * static helper surface, so both paths should now report 0 B/op; this tool verifies that and keeps
 * the regression visible.
 *
 * <p>It measures, per operation, the allocated bytes from
 * {@link com.sun.management.ThreadMXBean#getCurrentThreadAllocatedBytes()}, and runs a realistic
 * stage-1 classification chain both through the current {@code Simd8} helpers and the raw
 * {@code ByteVector} chain, comparing time, allocation and (for the kernel) output equality.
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

    /** Per-operation allocation: the raw {@code ByteVector} chain vs the {@code Simd8} helpers. */
    private static void measurePerOpAllocation() throws Exception {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(256);
            for (int i = 0; i < 256; i++) {
                seg.set(ValueLayout.JAVA_BYTE, i, (byte) (i * 7));
            }
            final ByteVector v = Simd8.load(seg, 0);
            final ByteVector w = Simd8.load(seg, 64);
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
                    allocatedPerOp(() -> sink += Simd8.anyBitSet(Simd8.or(v, w)) ? 1 : 0, n));
            System.out.printf(Locale.ROOT, "  Simd8.or + and + anyBitSet         : %8.1f%n",
                    allocatedPerOp(() -> sink += Simd8.anyBitSet(Simd8.and(Simd8.or(v, w), v)) ? 1 : 0, n));
            System.out.printf(Locale.ROOT, "  Simd8.prev + anyBitSet             : %8.1f%n",
                    allocatedPerOp(() -> sink += Simd8.anyBitSet(Simd8.prev(v, 1, w)) ? 1 : 0, n));
            System.out.printf(Locale.ROOT, "  Simd8.lookup16 + anyBitSet         : %8.1f%n",
                    allocatedPerOp(() -> sink += Simd8.anyBitSet(Simd8.lookup16(table, v)) ? 1 : 0, n));
        }
    }

    /** Time and allocation for the classification chain, Simd8 helpers vs raw ByteVector, plus equality. */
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

            System.out.printf(Locale.ROOT, "  raw ByteVector  : %6.2f ns/block  %8.1f B/block%n",
                    deallocNs, (double) deallocBytes);
            System.out.printf(Locale.ROOT, "  Simd8 helpers   : %6.2f ns/block  %8.1f B/block%n",
                    wrappedNs, (double) wrappedBytes);
            if (wrappedNs > 0) {
                System.out.printf(Locale.ROOT, "  ratio           : %.2fx%n", wrappedNs / deallocNs);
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

    /**
     * The stage-1 classification chain through the {@link Simd8} static helpers (which, after the
     * de-allocation refactor, must allocate nothing and match the raw register chain). Named
     * {@code wrappedClassify} for continuity with the original diagnostic.
     */
    private static long wrappedClassify(MemorySegment seg, long off, ByteVector opTable,
                                        ByteVector wsTable) {
        long ws = 0;
        long op = 0;
        for (int i = 0; i < NUM_CHUNKS; i++) {
            ByteVector chunk = Simd8.load(seg, off + (long) i * VLEN);
            ByteVector index = Simd8.wrappingAdd(chunk, Simd8.splat(3));
            long opChunk = Simd8.eqToBitmask(Simd8.lookup16HighNibble(opTable, index), chunk);
            long wsChunk = Simd8.eqToBitmask(Simd8.lookup16(wsTable, chunk), chunk);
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