package org.simdjson.internal;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Verifies the {@link TapeType} tag-to-constant lookup against the C++ tag characters
 * ({@code include/simdjson/internal/tape_type.h}).
 *
 * <p>The lookup is written as an allocation-free table index rather than a scan over
 * {@link TapeType#values()}, because {@code TapeRef.tapeRefType()} decodes every tape entry through
 * it: one call per element while navigating, plus one per skipped container. A profiling pass on
 * {@code twitter.json} put the old {@code values()}-cloning scan at 22.8% of the samples and 59.9%
 * of the bytes allocated by a full DOM walk (5.2 MB per document, against Jackson's 1.56 MB);
 * replacing it cost nothing semantically and moved the walk from 450 to 566 parses/s. The checks
 * below pin both halves of that contract — identical answers to a brute-force scan, and no
 * per-lookup allocation.
 */
class TapeTypeTest {

    @Test
    void everyConstantRoundTripsThroughItsTag() {
        for (TapeType type : TapeType.values()) {
            assertSame(type, TapeType.fromTag(type.tag()), () -> "tag mismatch for " + type);
        }
    }

    @Test
    void tagsAreTheCppCharacterCodesAndAreUnique() {
        // C++ assigns each tape_type the char value of its discriminator letter.
        assertEquals('r', TapeType.ROOT.tag());
        assertEquals('[', TapeType.START_ARRAY.tag());
        assertEquals('{', TapeType.START_OBJECT.tag());
        assertEquals(']', TapeType.END_ARRAY.tag());
        assertEquals('}', TapeType.END_OBJECT.tag());
        assertEquals('"', TapeType.STRING.tag());
        assertEquals('l', TapeType.INT64.tag());
        assertEquals('u', TapeType.UINT64.tag());
        assertEquals('d', TapeType.DOUBLE.tag());
        assertEquals('t', TapeType.TRUE_VALUE.tag());
        assertEquals('f', TapeType.FALSE_VALUE.tag());
        assertEquals('n', TapeType.NULL_VALUE.tag());
        assertEquals('Z', TapeType.BIGINT.tag());

        // Uniqueness is what makes the table index well-defined: a duplicated tag would silently
        // shadow one constant instead of failing, because the table is filled last-write-wins.
        java.util.Set<Integer> tags = new java.util.HashSet<>();
        for (TapeType type : TapeType.values()) {
            assertTrue(tags.add(type.tag()), () -> "duplicate tape tag: " + type);
        }
        assertEquals(TapeType.values().length, tags.size());
    }

    /**
     * The table must agree with a brute-force scan over the constants for every possible byte
     * value, including the free slots between the thirteen tags.
     */
    @Test
    void wholeByteDomainAgreesWithBruteForceScan() {
        for (int value = 0; value <= 0xFF; value++) {
            final int tag = value;
            TapeType expected = scanFor(tag);
            TapeType actual = TapeType.fromTag(tag);
            if (expected == null) {
                assertNull(actual, () -> "unassigned tag 0x" + Integer.toHexString(tag) + " must yield null");
            } else {
                assertSame(expected, actual, () -> "wrong constant for tag 0x" + Integer.toHexString(tag));
            }
        }
    }

    /**
     * A corrupt or non-8-bit tag must never alias onto the constant that owns its low byte: the
     * table lookup has to stay guarded on the full integer, mirroring the equality comparison the
     * scan performed.
     */
    @Test
    void tagsOutsideTheByteRangeYieldNullInsteadOfAliasing() {
        assertNull(TapeType.fromTag(-1));
        assertNull(TapeType.fromTag(-128));
        assertNull(TapeType.fromTag(0x100 + '"'));   // low byte is STRING's tag
        assertNull(TapeType.fromTag(0x100 + 'f'));   // low byte is FALSE_VALUE's tag
        assertNull(TapeType.fromTag(0x8000_0000));     // sign bit set: >>> 8 guard must reject it
        assertNull(TapeType.fromTag(0x1_0000 + '"'));   // seventeen bits wide
        assertNull(TapeType.fromTag(Integer.MIN_VALUE));
        assertNull(TapeType.fromTag(Integer.MAX_VALUE));
        assertNotNull(TapeType.fromTag('"'));        // sanity: the unmasked tag still resolves
    }

    /**
     * The lookup sits on the hot path of every tape read, so it may not allocate.
     *
     * <p>The regression this guards is subtle: {@code values()} clones the enum's backing array on
     * <em>every</em> call, so a scan-based {@code fromTag} generated roughly 72 bytes of garbage per
     * element (header plus thirteen compressed references), which escape analysis only sometimes
     * manages to remove. A table index performs pointer-sized work only, so the budget below is far
     * tighter than the old behaviour even when C2 happens to elide the clone.
     */
    @Test
    void lookupDoesNotAllocatePerCall() {
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        assumeTrue(threads.isThreadAllocatedMemorySupported(), "allocation counting unsupported");
        boolean wasEnabled = threads.isThreadAllocatedMemoryEnabled();
        if (!wasEnabled) {
            threads.setThreadAllocatedMemoryEnabled(true);
            assumeTrue(threads.isThreadAllocatedMemoryEnabled(), "cannot enable allocation counting");
        }
        try {
            int[] tags = new int[TapeType.values().length];
            for (int i = 0; i < tags.length; i++) {
                tags[i] = TapeType.values()[i].tag();
            }

            // Compile the loop first: interpreted code allocates for unrelated reasons.
            long sink = 0;
            for (int i = 0; i < 500_000; i++) {
                sink += TapeType.fromTag(tags[i % tags.length]).tag();
            }

            long threadId = Thread.currentThread().threadId();
            int iterations = 2_000_000;
            long before = threads.getThreadAllocatedBytes(threadId);
            for (int i = 0; i < iterations; i++) {
                sink += TapeType.fromTag(tags[i % tags.length]).tag();
            }
            long allocated = threads.getThreadAllocatedBytes(threadId) - before;
            double perCall = (double) allocated / iterations;

            assertTrue(sink > 0, "lookup results must be consumed");
            assertTrue(perCall < 8.0,
                    () -> String.format("fromTag allocated %.1f B/call (budget 8 B/call; a values()"
                            + " clone costs ~72 B)", perCall));
        } finally {
            if (!wasEnabled) {
                threads.setThreadAllocatedMemoryEnabled(false);
            }
        }
    }

    /** The reference semantics: linear scan over the constants, first match wins. */
    private static TapeType scanFor(int tag) {
        for (TapeType type : TapeType.values()) {
            if (type.tag() == tag) {
                return type;
            }
        }
        return null;
    }
}
