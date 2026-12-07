package org.simdjson.dom;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Contract of {@link KeyValuePair}, centred on the property that makes object traversal cheap: the
 * key is decoded from the tape <em>on demand</em>, not once per iteration step.
 *
 * <p>In its eager form this API allocated a {@code byte[]} plus a {@code String} for every member of
 * every object visited. On twitter.json that measured 22% of CPU in a values-only walk and pushed
 * navigation past Jackson's whole tree build in garbage (2.10 MB vs 1.56 MB per parse), which is the
 * opposite of what a lazily-materialised DOM is for. Two tests below pin the behaviour: one asserts
 * the observable semantics of deferred decoding, the other gates the allocation of a values-only
 * walk against a key-touching walk so re-introducing eager decoding fails the build.
 */
class KeyValuePairTest {

    /** Keys arrive in tape order, unescaped, paired with their values. */
    @Test
    void iteratesFieldsInTapeOrderWithUnescapedKeys() {
        try (DomParser parser = new DomParser()) {
            DomElement obj = parser.parse(DOC).atKey("o");
            List<String> keys = new ArrayList<>();
            List<ElementType> types = new ArrayList<>();
            for (KeyValuePair field : obj.getObject()) {
                keys.add(field.key());
                types.add(field.value().type());
            }
            assertEquals(List.of("a", "b\\c", "d\u00e9", "e"), keys);
            assertEquals(List.of(ElementType.STRING, ElementType.INT64, ElementType.BOOL,
                    ElementType.NULL_VALUE), types);
        }
    }

    /**
     * Deferred decoding: the first {@link KeyValuePair#key()} call materialises and caches the
     * string, so repeated access costs nothing extra and separate pairs never share a decode.
     */
    @Test
    void keyDecodesOnceAndCaches() {
        try (DomParser parser = new DomParser()) {
            DomElement obj = parser.parse(DOC).atKey("o");
            Iterator<KeyValuePair> it = obj.getObject().iterator();
            KeyValuePair first = it.next();
            assertSame(first.key(), first.key(), "repeated key() must reuse the cached String");
            assertEquals("a", first.key());

            // Another pass over the same slot produces an independent pair with its own decode.
            KeyValuePair again = obj.getObject().iterator().next();
            assertNotSame(first.key(), again.key());
            assertEquals(first.key(), again.key());
        }
    }

    /** Key metadata must be readable without producing the key string at all. */
    @Test
    void keyLengthAndByteComparisonDoNotDecode() {
        try (DomParser parser = new DomParser()) {
            DomElement obj = parser.parse(DOC).atKey("o");
            Iterator<KeyValuePair> it = obj.getObject().iterator();

            assertEquals(1, it.next().keyLength());                                   // "a"
            KeyValuePair escaped = it.next();                                          // "b\\c" -> b\c
            assertEquals(3, escaped.keyLength());
            assertTrue(escaped.keyEqualsBytes("b\\c".getBytes(StandardCharsets.UTF_8)));
            assertFalse(escaped.keyEqualsBytes("b\\\\c".getBytes(StandardCharsets.UTF_8)));
            assertFalse(escaped.keyEqualsBytes("a".getBytes(StandardCharsets.UTF_8)));

            KeyValuePair accented = it.next();                                         // "dé"
            assertEquals(3, accented.keyLength(), "e-acute is two UTF-8 bytes");
            assertEquals(2, accented.key().length(), "but one UTF-16 unit");
            assertTrue(accented.keyEqualsBytes("d\u00e9".getBytes(StandardCharsets.UTF_8)));
            assertFalse(accented.keyEqualsBytes("de".getBytes(StandardCharsets.UTF_8)));

            assertTrue(it.next().keyEqualsBytes("e".getBytes(StandardCharsets.UTF_8)));
        }
    }

    /** A detached pair (already-decoded key) supports the whole surface through re-encoding. */
    @Test
    void detachedPairSupportsTheSameSurface() {
        try (DomParser parser = new DomParser()) {
            DomElement value = parser.parse("{\"k\":true}").atKey("k");
            KeyValuePair detached = new KeyValuePair("d\u00e9", value);
            assertEquals("d\u00e9", detached.key());
            assertSame(value, detached.value());
            assertEquals(3, detached.keyLength(), "derived by re-encoding the literal key");
            assertTrue(detached.keyEqualsBytes("d\u00e9".getBytes(StandardCharsets.UTF_8)));
            assertFalse(detached.keyEqualsBytes("de".getBytes(StandardCharsets.UTF_8)));

            assertThrows(NullPointerException.class, () -> new KeyValuePair(null, value));
            assertThrows(NullPointerException.class, () -> new KeyValuePair("k", null));
        }
    }

    /**
     * Record-compatible identity and rendering: comparison goes through {@code key()}, so a
     * tape-backed pair and a detached pair carrying the same key and value are interchangeable.
     */
    @Test
    void equalsHashCodeToStringAgreeAcrossRepresentations() {
        try (DomParser parser = new DomParser()) {
            DomElement obj = parser.parse(DOC).atKey("o");
            KeyValuePair backed = obj.getObject().iterator().next();          // tape-backed "a"
            KeyValuePair twin = new KeyValuePair("a", backed.value());        // detached same pair

            assertEquals(backed, twin);
            assertEquals(twin, backed);
            assertEquals(backed.hashCode(), twin.hashCode());
            assertEquals("KeyValuePair[key=a, value=" + backed.value() + "]", backed.toString());
            assertEquals(backed.toString(), twin.toString());
            assertFalse(backed.equals(new KeyValuePair("b", backed.value())));
        }
    }

    /**
     * The regression gate: walking an object for its values must not decode keys.
     *
     * <p>Self-calibrating rather than absolute, because the wrapper objects an iteration has to
     * hand out ({@code KeyValuePair}, {@code DomElement}, their tape reference) dominate the left
     * side and how much of that escape analysis removes varies with JDK and inlining luck. What
     * cannot vary is the delta: reading a key additionally costs a {@code byte[]} copy out of the
     * string buffer plus a UTF-8 decode. Under the old eager implementation the two walks allocated
     * identically (ratio ~1.0) because both decoded every key; a deferred decode keeps the
     * values-only walk clearly cheaper. Budget: 0.75x, plus an absolute floor so the assertion
     * cannot pass by both sides measuring nothing.
     */
    @Test
    void valuesOnlyWalkDoesNotPayForKeyDecoding() {
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        assumeTrue(threads.isThreadAllocatedMemorySupported(), "allocation counting unsupported");
        boolean wasEnabled = threads.isThreadAllocatedMemoryEnabled();
        if (!wasEnabled) {
            threads.setThreadAllocatedMemoryEnabled(true);
            assumeTrue(threads.isThreadAllocatedMemoryEnabled(), "cannot enable allocation counting");
        }
        try (DomParser parser = new DomParser()) {
            DomElement obj = parser.parse(DOC).atKey("o");
            // Warm up: interpreted/incomplete compilation allocates for unrelated reasons.
            long warm = 0;
            for (int i = 0; i < 200_000; i++) {
                warm += touchValues(obj) + touchKeys(obj);
            }
            assertTrue(warm > 0);

            long threadId = Thread.currentThread().threadId();
            int rounds = 200_000;
            double perFieldValues = bytesPerField(threads, threadId, rounds, true);
            double perFieldKeys = bytesPerField(threads, threadId, rounds, false);

            assertTrue(perFieldKeys - perFieldValues > 8.0,
                    () -> String.format("touching keys allocated only %.1f B/field more than reading"
                                    + " values alone (%.1f vs %.1f): the measurement is not resolving"
                                    + " the decode cost",
                            perFieldKeys - perFieldValues, perFieldKeys, perFieldValues));
            assertTrue(perFieldValues < 0.75 * perFieldKeys,
                    () -> String.format("values-only walk allocated %.1f B/field vs %.1f B/field when"
                                    + " keys are read: iteration appears to decode keys eagerly again",
                            perFieldValues, perFieldKeys));
        } finally {
            if (!wasEnabled) {
                threads.setThreadAllocatedMemoryEnabled(false);
            }
        }
    }

    private static double bytesPerField(ThreadMXBean threads, long threadId, int rounds,
                                        boolean valuesOnly) {
        DomParser parser = new DomParser();
        try {
            DomElement obj = parser.parse(DOC).atKey("o");
            long before = threads.getThreadAllocatedBytes(threadId);
            long fields = 0;
            for (int r = 0; r < rounds; r++) {
                fields += valuesOnly ? touchValues(obj) : touchKeys(obj);
            }
            long allocated = threads.getThreadAllocatedBytes(threadId) - before;
            assertTrue(fields > 0);
            return (double) allocated / fields;
        } finally {
            parser.close();
        }
    }

    /** Walks every field reading only its value: the shape that must stay allocation-light. */
    private static long touchValues(DomElement object) {
        long n = 0;
        for (KeyValuePair field : object.getObject()) {
            if (field.value().type() != null) {
                n++;
            }
        }
        return n;
    }

    /** Same walk, additionally decoding each key. */
    private static long touchKeys(DomElement object) {
        long n = 0;
        for (KeyValuePair field : object.getObject()) {
            if (field.key().isEmpty()) {
                assertNull(field.value());   // unreachable; keeps the decode live
            }
            n++;
        }
        return n;
    }

    /**
     * Four members exercising the interesting cases: a short plain key, one whose unescaped form
     * differs from its JSON spelling, one multi-byte key, and a null value.
     */
    private static final String DOC = "{\"o\":{\"a\":\"1\",\"b\\\\c\":2,\"d\u00e9\":true,\"e\":null},\"arr\":[{\"f\":1}]}";
}
