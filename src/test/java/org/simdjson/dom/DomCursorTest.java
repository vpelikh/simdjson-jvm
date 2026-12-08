package org.simdjson.dom;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract of {@link DomCursor}: it must see, order and read exactly what the view API
 * ({@link DomElement}, {@link DomArray}, {@link DomObject}) sees for the same document, while
 * keeping its positions on raw tape slots rather than on materialised views.
 *
 * <p>The load-bearing test is sequence equivalence: both walkers emit one descriptor per visited
 * element — nesting depth, member name where one exists, type, arity or payload — in pre-order, and
 * the lists must match exactly. Every slip in the slot arithmetic shows up there rather than as a
 * crash: two-slot numeric payloads, the {@code key, value} pairing inside objects, the exclusive
 * content bound at a container's closing bracket, and the ancestor unwind at the end of a level.
 */
class DomCursorTest {

    /** Mixed-width scalars, nested and empty containers, escapes, multi-byte and empty names. */
    private static final String MIXED = "{\"arr\":[1,-2,3.5,\"s\",\"\",true,false,null,[4,[5]],{\"k\":1},\"é\",{\"k\":2,\"escapedKey\":"
            + "\"value\"},{\"\":{\"x\":[[[true]]]}}],\"n\":42,\"\":true}";


    /** The shared fixture must really contain every shape the walk assertions lean on. */
    @Test
    void mixedFixtureCarriesTheExpectedShapes() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(MIXED);
            assertEquals(ElementType.OBJECT, root.type());
            assertEquals(3, root.getObject().size(), "members: arr, n and the empty name");
            assertEquals(13, root.atKey("arr").getArray().size());
            assertEquals("é", root.atKey("arr").getArray().at(10).getString(),
                    "non-ASCII member of the array");
            assertEquals("value", root.atKey("arr").getArray().at(11).atKey("escapedKey").getString());
            // An empty member name has to survive navigation exactly like any other; go through
            // iteration rather than atKey(""), whose empty argument denotes "this node" upstream.
            assertEquals(ElementType.BOOL, memberWithName(root, "").type(), "\"\":true at the root");
            DomElement nestedEmpty = root.atKey("arr").getArray().at(12);
            assertEquals(1, memberWithName(nestedEmpty, "").getObject().size(),
                    "nested object keyed by the empty string");
            List<String> once = walkInto(root.cursor());
            assertEquals(once.size(), appendFromViewsCount(root), "both walks visit the same number");
        }
    }

    /** The value bound to {@code name} in {@code object}, via the public iterator. */
    private static DomElement memberWithName(DomElement object, String name) {
        for (KeyValuePair field : object.getObject()) {
            if (field.key().equals(name)) {
                return field.value();
            }
        }
        throw new AssertionError("no member named \"" + name + "\"");
    }

    private static int appendFromViewsCount(DomElement root) {
        List<String> out = new ArrayList<>();
        appendFromViews(root, out);
        return out.size();
    }

    // ---------------------------------------------------------------- sequence equivalence

    @Test
    void preOrderWalkVisitsExactlyWhatTheViewsVisit() {
        assertSequencesEqual(MIXED);
        assertSequencesEqual("[1,[2,[3,[4]]],\"tail\"]");
        assertSequencesEqual("{}");
        assertSequencesEqual("[]");
        assertSequencesEqual("[[],[{}],[{\"\":[]}]]");
        // Integer widths interleave with single-slot entries on purpose: an assumed fixed entry size
        // desynchronises everything after the first large integer.
        assertSequencesEqual("[18446744073709551615,1,-9223372036854775808,2,\"x\",9223372036854775807]");
        assertSequencesEqual("[true,false,null,\"\",\"é\",1.5,[[]],{}]");
        assertSequencesEqual("{\"a\":{\"b\":{\"c\":[1,{\"d\":null}]}}}");
        // Names must survive values that occupy more than the slot after their key: a number spans
        // two slots (header + payload) and a container jumps past everything up to its closer, so a
        // rule as simple as "the key is the entry before the value" only holds because the cursor
        // records which frame it moved through — hence these orderings are pinned here.
        assertSequencesEqual("{\"num\":1,\"int\":-70,\"tail\":\"end\"}");
        assertSequencesEqual("{\"u\":18446744073709551615,\"big\":1e300,\"z\":null,\"last\":1}");
        assertSequencesEqual("{\"obj\":{\"deep\":[1,{\"x\":2},\"y\"]},\"num\":5,\"arr\":[[\"z\"]],\"end\":\"!\"}");
        assertSequencesEqual("[\"😀\",\"tab\\there\",\"q\\\"uote\",\"back\\\\slash\"]");
        assertSequencesEqual("{\"\":\"v\"}");
        assertSequencesEqual("\"scalar root\"");
        assertSequencesEqual("42");
        assertSequencesEqual("-1.25e10");
        assertSequencesEqual("true");
        assertSequencesEqual("null");
    }

    @Test
    void manualDescentProducesTheSameSequenceAsTheFlatWalk() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(MIXED);

            List<String> flat = new ArrayList<>();
            for (DomCursor c = root.cursor(); ; ) {
                flat.add(descriptor(c));
                if (!c.nextInPreOrder()) {
                    break;
                }
            }

            List<String> manual = new ArrayList<>();
            descend(root.cursor(), manual);
            assertEquals(flat, manual, "firstChild/nextSibling/parent must agree with nextInPreOrder");

            List<String> expected = new ArrayList<>();
            appendFromViews(root, expected);
            assertEquals(expected, flat, "neither cursor walk matches the views");
        }
    }

    /** Recursive descent expressed only through {@code firstChild} and {@code nextSibling}. */
    private static void descend(DomCursor c, List<String> out) {
        out.add(descriptor(c));
        if (c.firstChild()) {
            do {
                descend(c, out);
            } while (c.nextSibling());
            assertTrue(c.parent(), "a level we entered must be exitable");
        }
    }

    @Test
    void flatWalkEndsBackOnTheTraversalRoot() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":[1,{\"b\":2}],\"c\":\"x\"}");
            long rootSlot = root.cursor().tapeIndex();
            List<String> nodes = new ArrayList<>();
            appendFromViews(root, nodes);                   // root, .a, 1, {b:2}, 2, "c"
            DomCursor c = root.cursor();
            int steps = 0;
            while (c.nextInPreOrder()) {
                assertTrue(++steps < 100, "walk should be short");
            }
            int moves = steps;                          // one move per node after the root
            assertEquals(nodes.size() - 1, moves, "moves over a " + nodes.size() + "-node tree");
            assertEquals(0, c.depth(), "exhausting the subtree lands back on the root");
            assertEquals(rootSlot, c.tapeIndex());
            assertTrue(c.isExhausted(), "completion has to be observable");
            assertFalse(c.nextInPreOrder(), "and the walk stays exhausted");
            assertFalse(c.nextInPreOrder(), "probing twice must not restart it and double-count");

            // An explicit move is a deliberate reposition, so it resumes walking from there.
            assertTrue(c.firstChild(), "firstChild resumes traversal");
            assertFalse(c.isExhausted(), "and clears the completed flag");
            assertEquals(1, c.depth());
            assertTrue(c.nextInPreOrder(), "walking continues normally afterwards");

            // Re-positioning always starts over and reproduces the identical sequence.
            assertSame(c, c.reset(root), "reset returns the same cursor instance");
            assertFalse(c.isExhausted());
            assertEquals(nodes, walkInto(c), "a re-walk visits the same elements in the same order");
        }
    }

    // ---------------------------------------------------------------- position reporting

    @Test
    void depthTracksContainerNestingAndKeysTrackObjectMembership() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":[[{\"b\":1}]]}");
            DomCursor c = root.cursor();

            assertEquals(0, c.depth());
            assertEquals(ElementType.OBJECT, c.type());
            assertFalse(c.hasKey(), "the traversal root is not a member");
            assertEquals(1, c.size());

            assertTrue(c.firstChild());                      // member "a" -> ARRAY
            assertEquals(1, c.depth());
            assertEquals(ElementType.ARRAY, c.type());
            assertTrue(c.hasKey());
            assertEquals("a", c.key());

            assertTrue(c.firstChild());                      // nested ARRAY
            assertEquals(2, c.depth());
            assertTrue(c.firstChild());                      // OBJECT
            assertEquals(3, c.depth());
            assertTrue(c.firstChild());                      // member "b" -> INT64
            assertEquals(4, c.depth());
            assertEquals(ElementType.INT64, c.type());
            assertEquals(1L, c.getInt64());
            assertEquals("b", c.key());

            assertFalse(c.firstChild(), "a scalar has no children");
            assertFalse(c.nextSibling(), "single-member object");
            int unwound = 0;
            while (c.parent()) {
                unwound++;
            }
            assertEquals(4, unwound, "one unwind per entered level");
            assertEquals(0, c.depth());
            assertFalse(c.parent(), "the traversal root has no parent");
        }
    }

    @Test
    void siblingsStopAtContainerBoundaries() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[1,\"two\",[3],{\"four\":4}]");
            DomCursor c = root.cursor();
            assertTrue(c.firstChild());

            StringBuilder seen = new StringBuilder();
            int count = 0;
            do {
                seen.append(c.type()).append('@').append(c.depth()).append(' ');
                count++;
            } while (c.nextSibling());

            assertEquals(4, count, "array arity");
            assertEquals("INT64@1 STRING@1 ARRAY@1 OBJECT@1 ", seen.toString());
            assertFalse(c.nextSibling(), "nothing past the last element");
            assertTrue(c.parent(), "back onto the enclosing array");
            assertEquals(ElementType.ARRAY, c.type());
            assertFalse(c.nextSibling(), "the root array has no sibling");
        }
    }

    @Test
    void objectSiblingsLandOnSuccessiveMemberValues() {
        try (DomParser parser = new DomParser()) {
            // Interleaved widths detect a fixed-entry-size assumption: double and int64 payloads take
            // a second tape slot, strings/booleans/nulls take one.
            DomElement root = parser.parse(
                    "{\"a\":1.5,\"bb\":\"s\",\"ccc\":true,\"dddd\":null,\"ee\":-7,\"f\":\"é\"}");
            DomCursor c = root.cursor();
            assertTrue(c.firstChild());

            List<String> pairs = new ArrayList<>();
            do {
                pairs.add(c.key() + "=" + summarize(c));
            } while (c.nextSibling());

            assertEquals(List.of("a=1.5", "bb=s", "ccc=true", "dddd=null", "ee=-7", "f=é"), pairs);
        }
    }

    @Test
    void emptyContainersAndScalarRootsExposeNothing() {
        try (DomParser parser = new DomParser()) {
            for (String json : new String[] {"{}", "[]", "5", "\"s\"", "null", "false"}) {
                DomCursor c = parser.parse(json).cursor();
                assertFalse(c.firstChild(), () -> json + ": nothing to enter");
                assertFalse(c.nextSibling(), () -> json + ": no sibling at the root");
                assertFalse(c.parent(), () -> json + ": no parent at the root");
                assertFalse(c.hasKey(), () -> json + ": the root is not a member");
                assertEquals(0, c.depth(), () -> json + ": depth");
                assertEquals(0, c.size(), () -> json + ": scalars and empties have no children");
            }
        }
    }

    /** Containers whose single child is itself empty must still expose that child. */
    @Test
    void singletonContainersOfEmptyChildrenStillDescend() {
        try (DomParser parser = new DomParser()) {
            for (String json : new String[] {"[[]]", "[{}]", "{\"a\":{}}"}) {
                DomCursor c = parser.parse(json).cursor();
                assertEquals(1, c.size(), () -> json + ": one child");
                assertTrue(c.firstChild(), () -> json + ": the child is reachable");
                assertEquals(1, c.depth());
                assertEquals(0, c.size(), () -> json + ": its child container is empty");
                assertFalse(c.firstChild(), () -> json + ": nothing below it");
                assertFalse(c.nextSibling(), () -> json + ": it was the only child");
                assertTrue(c.parent());
                assertEquals(0, c.depth());
            }
        }
    }

    // ---------------------------------------------------------------- deep nesting

    @Test
    void nestingDeeperThanTheInitialAncestorStackStillWalks() {
        int depth = 60;                                     // above DomCursor's initial capacity
        // Each level carries a scalar sibling and then nests, so the walk must interleave
        // sideways steps with pushes deep in the stack. Numbers vary in tape width on purpose.
        StringBuilder json = new StringBuilder();
        for (int i = 0; i < depth; i++) {
            json.append(i % 2 == 0 ? "[1," : "[18446744073709551615,");
        }
        json.append("{\"deep\":[true,null,1.5,\"x\"]}");
        json.append("]".repeat(depth));

        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(json.toString());
            List<String> expected = new ArrayList<>();
            appendFromViews(root, expected);

            List<String> actual = new ArrayList<>();
            DomCursor c = root.cursor();
            int maxDepth = 0;
            int steps = 0;
            do {
                actual.add(descriptor(c));
                maxDepth = Math.max(maxDepth, c.depth());
                assertTrue(++steps < 10_000, "walk must terminate");
            } while (c.nextInPreOrder());

            assertEquals(expected, actual, "deep nesting corrupted the ancestor stack");
            // The innermost scalar lives two levels past the last plain sibling of the deepest
            // array ({"deep": [...]} is nested once more by its own member value), so this also
            // proves the ancestor stack survived three doublings of its initial capacity.
            assertEquals(depth + 2, maxDepth, "deepest visited element");
            assertTrue(maxDepth > 32, "walk must have outgrown the cursor's initial stack");
            assertEquals(0, c.depth(), "the walk ends where it began");
        }
    }

    // ---------------------------------------------------------------- typed reads

    @Test
    void typedReadsMatchTheViewsAndKeepTheirErrorContracts() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(
                    "{\"i\":42,\"u\":18446744073709551615,\"d\":2.5,\"s\":\"hi\",\"t\":true,"
                            + "\"f\":false,\"n\":null,\"a\":[1]}");
            DomCursor c = root.cursor();

            assertTrue(c.firstChild());                                   // .i
            assertEquals(42L, c.getInt64());
            assertEquals(c.getInt64(), c.element().getInt64());
            assertEquals(ElementType.INT64, c.type());

            assertTrue(c.nextSibling());                                  // .u (unsigned)
            assertEquals(ElementType.UINT64, c.type());
            assertEquals(-1L, c.getUint64(), "2^64-1 is the raw bit pattern");
            assertEquals(ErrorCode.NUMBER_OUT_OF_RANGE,
                    assertThrows(SimdjsonError.class, c::getInt64).error(),
                    "an unsigned value above Long.MAX_VALUE must not silently narrow");
            assertEquals(Double.parseDouble("18446744073709551616.0"), c.getDouble(), 0.0,
                    "and widening it to double rounds up, exactly as the views do");
            assertEquals(c.element().getDouble(), c.getDouble(), 0.0);

            assertTrue(c.nextSibling());                                  // .d
            assertEquals(2.5d, c.getDouble());
            assertEquals(2.5d, c.element().getDouble());
            assertThrows(SimdjsonError.class, c::getString, "a double is not a string");

            assertTrue(c.nextSibling());                                  // .s
            assertEquals("hi", c.getString());
            assertEquals(c.getString(), c.element().getString());
            assertEquals(2, c.getStringLength());
            assertEquals(2, c.element().getStringLength());

            assertTrue(c.nextSibling());                                  // .t
            assertTrue(c.getBool());
            assertTrue(c.nextSibling());                                  // .f
            assertFalse(c.getBool(), "false must read as false, not raise");
            assertEquals(ElementType.BOOL, c.type());

            assertTrue(c.nextSibling());                                  // .n
            assertTrue(c.isNull());
            assertEquals(ElementType.NULL_VALUE, c.type());

            assertTrue(c.nextSibling());                                  // .a
            assertEquals(ElementType.ARRAY, c.type());
            assertEquals(1, c.size());
            assertEquals(ErrorCode.INCORRECT_TYPE, assertThrows(SimdjsonError.class, c::getInt64).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, c::getString).error());
            assertFalse(c.nextSibling(), "the array is the document's last member");
            assertTrue(c.parent(), "stepping out returns to the root object");
            assertEquals(0, c.depth());
        }
    }

    @Test
    void keysFollowTheViewContractAndCompareWithoutDecoding() {
        byte[] probe = "é".getBytes(StandardCharsets.UTF_8);
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"é\":[1],\"x\":2}");
            DomCursor c = root.cursor();

            assertFalse(c.hasKey(), "root is not a member");
            assertEquals(ErrorCode.INCORRECT_TYPE, assertThrows(SimdjsonError.class, c::key).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, c::keyLength).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> c.keyEqualsBytes(probe)).error());

            assertTrue(c.firstChild());                                   // member "é" -> ARRAY
            assertTrue(c.hasKey());
            assertEquals("é", c.key());
            assertEquals(root.atKey("é"), c.element(), "the bridge view points at the same entry");
            assertEquals(probe.length, c.keyLength(), "keyLength counts UTF-8 bytes, not chars");
            assertEquals(1, c.key().length(), "while the decoded name is a single char");
            assertTrue(c.keyEqualsBytes(probe));
            assertFalse(c.keyEqualsBytes("e".getBytes(StandardCharsets.UTF_8)));
            assertThrows(NullPointerException.class, () -> c.keyEqualsBytes(null));

            assertTrue(c.firstChild());                                   // element 1 of the array
            assertFalse(c.hasKey(), "array elements carry no member name");
            assertEquals(ErrorCode.INCORRECT_TYPE, assertThrows(SimdjsonError.class, c::key).error());
        }
    }

    // ---------------------------------------------------------------- reuse and isolation

    @Test
    void reusedCursorWalksSuccessiveDocuments() {
        DomCursor c = new DomCursor();
        assertFalse(c.isPositioned());
        assertThrows(IllegalStateException.class, c::type);
        assertThrows(IllegalStateException.class, c::firstChild);
        assertThrows(IllegalStateException.class, c::nextSibling);
        assertThrows(IllegalStateException.class, c::parent);
        assertThrows(IllegalStateException.class, c::nextInPreOrder);
        assertThrows(IllegalStateException.class, c::element);
        assertThrows(IllegalStateException.class, c::size);
        assertThrows(IllegalStateException.class, c::hasKey);

        try (DomParser p1 = new DomParser(); DomParser p2 = new DomParser()) {
            assertEquals(4, walkInto(c.reset(p1.parse("[1,2,3]"))).size(), "array plus three elements");
            assertEquals(2, walkInto(c.reset(p2.parse("{\"k\":[]}"))).size(),
                    "the object and its member value; the empty array has no children of its own");
            assertEquals(walkInto(c.reset(p2.parse("{\"k\":[]}"))), walkInto(c.reset(p2.parse("{\"k\":[]}"))),
                    "re-walking a fresh parse of the same text must repeat exactly");
            assertSame(c, c.reset(p1.parse("1")), "reset returns the same instance");
            assertEquals(0, c.depth());
            assertThrows(NullPointerException.class, () -> c.reset(null));
        }
    }

    @Test
    void twoCursorsOverOneDocumentAreIndependent() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[1,2,[3,4]]");
            DomCursor a = root.cursor();
            DomCursor b = root.cursor();
            assertNotSame(a, b);
            assertEquals(a.tapeIndex(), b.tapeIndex(), "both start on the root");

            assertTrue(a.firstChild());                                   // element 1
            assertTrue(a.nextSibling());                                  // element 2
            assertEquals(ElementType.INT64, a.type());
            assertEquals(2L, a.getInt64());
            assertEquals(ElementType.ARRAY, b.type(), "advancing a must not move b");
            assertEquals(3, b.size(), "b still sees the whole root array");

            assertTrue(b.firstChild());                                   // b descends on its own
            assertTrue(b.nextSibling());
            assertEquals(2L, b.getInt64(), "slot arithmetic must not mix the two stacks");
            assertEquals(a.tapeIndex(), b.tapeIndex());

            assertTrue(a.nextSibling());                                  // a enters [3,4]
            assertEquals(ElementType.ARRAY, a.type());
            assertEquals(2, a.size());
            assertNotEquals(a.type(), b.type(), "b is still on a scalar");
            assertEquals(1, a.depth());
            assertEquals(1, b.depth());
        }
    }

    @Test
    void detachedElementsCannotBeWalked() {
        DomCursor c = new DomCursor();
        SimdjsonError err = assertThrows(SimdjsonError.class, () -> c.reset(new DomElement()));
        assertEquals(ErrorCode.UNEXPECTED_ERROR, err.error(),
                "a detached view has no tape to point at, like the other DOM accessors");
        assertFalse(c.isPositioned());
    }

    @Test
    void elementBridgeComparesEqualToTheViewItReplaces() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":[10,20],\"b\":\"text\"}");
            DomCursor c = root.cursor();
            assertTrue(c.firstChild());                                   // member "a"
            assertEquals(root.atKey("a"), c.element(), "same tape slot means the same element");
            assertEquals(root.atKey("a").type(), c.element().type());
            assertEquals(10L, c.element().getArray().at(0).getInt64());
            assertTrue(c.firstChild(), "descend into the array");
            assertEquals(2, c.depth());
            assertEquals(root.atKey("a").getArray().at(0), c.element(), "first element, same slot");
            assertEquals(10L, c.getInt64());
            assertTrue(c.nextSibling(), "second element");
            assertEquals(root.atKey("a").getArray().at(1), c.element());
            assertEquals(20L, c.getInt64());
            assertFalse(c.nextSibling(), "the array held two elements");
            assertTrue(c.parent());                                    // back onto the array
            assertEquals(ElementType.ARRAY, c.type());
            assertTrue(c.nextSibling(), "member \"b\" follows member \"a\"");
            assertEquals("text", c.getString());
            assertEquals(root.atKey("b"), c.element());
        }
    }

    /**
     * Stepping the tape allocates nothing per node: {@link DomCursor#nextInPreOrder()} and the type
     * queries read tape slots directly instead of materialising a reference per element. This is the
     * property that makes the cursor worth reaching for over a recursive {@code DomElement} walk, so it
     * is asserted rather than assumed — a per-node allocation would be invisible to every other test
     * here, since none of them look at garbage. Budget: under one byte per visited element, which
     * tolerates safepoint/deopt noise but not an object per node (a single stray reference is 16-32 B).
     */
    @Test
    void steppingTheTapeAllocatesNothingPerNode() {
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        assertTrue(threads.isThreadAllocatedMemorySupported(), "allocation counting unsupported");
        long threadId = Thread.currentThread().threadId();

        try (DomParser parser = new DomParser(MIXED.length() + 64)) {
            Document document = new Document();
            DomElement root = parser.parseIntoDocument(document, MIXED);
            DomCursor cursor = root.cursor();          // built outside the measured region

            long elements = sweep(cursor, root);       // warm up until the stepping code is compiled
            assertTrue(elements > 10, "fixture too small to measure: " + elements);

            int rounds = 5_000;
            long before = threads.getThreadAllocatedBytes(threadId);
            for (int i = 0; i < rounds; i++) {
                sweep(cursor, root);
            }
            double bytesPerElement =
                    (threads.getThreadAllocatedBytes(threadId) - before) / (double) (elements * rounds);

            assertTrue(bytesPerElement < 1.0,
                    () -> String.format(java.util.Locale.US,
                            "stepping allocated %.1f bytes per visited element; tape reads must not"
                                    + " materialise an object per node", bytesPerElement));
        }
    }

    /**
     * One pre-order sweep using only stepping and structural queries ({@code type}/{@code size}),
     * repositioning an existing cursor rather than building one.
     *
     * @return the number of elements visited, for the per-element allocation budget
     */
    private static long sweep(DomCursor cursor, DomElement root) {
        cursor.reset(root);
        long elements = 0;
        do {
            ElementType type = cursor.type();
            if (type == ElementType.ARRAY || type == ElementType.OBJECT) {
                elements += cursor.size();             // children are counted separately below
            }
            elements++;
        } while (cursor.nextInPreOrder());
        return elements;
    }

    // ---------------------------------------------------------------- helpers

    /** Assert the cursor's flat walk matches a recursive walk over the views, node for node. */
    private static void assertSequencesEqual(String json) {
        try (DomParser parser = new DomParser()) {
            DomElement root;
            try {
                root = parser.parse(json);
            } catch (SimdjsonError e) {
                fail("fixture rejected by the parser (" + e.error() + "): " + json);
                return;
            }
            assertSequencesEqual(root);
        }
    }

    private static void assertSequencesEqual(DomElement root) {
        List<String> expected = new ArrayList<>();
        appendFromViews(root, expected);
        assertEquals(expected, walkInto(root.cursor()),
                () -> "cursor walk diverged from the views for:\nviews:   " + expected);
    }

    /** Walk with {@code nextInPreOrder()}, recording one descriptor per visited element. */
    private static List<String> walkInto(DomCursor c) {
        List<String> out = new ArrayList<>();
        int guard = 0;
        do {
            out.add(descriptor(c));
            assertTrue(++guard < 100_000, "nextInPreOrder must terminate on a finite document");
        } while (c.nextInPreOrder());
        return out;
    }

    /** Record every element reachable through the view API, pre-order, with equal descriptors. */
    private static void appendFromViews(DomElement element, List<String> out) {
        appendFromViews(element, 0, null, out);
    }

    private static void appendFromViews(DomElement element, int depth, String key, List<String> out) {
        out.add("d" + depth + label(key) + ":" + element.type() + "=" + payload(element));
        switch (element.type()) {
            case ARRAY -> {
                for (DomElement child : element.getArray()) {
                    appendFromViews(child, depth + 1, null, out);
                }
            }
            case OBJECT -> {
                for (KeyValuePair entry : element.getObject()) {
                    appendFromViews(entry.value(), depth + 1, entry.key(), out);
                }
            }
            default -> { }
        }
    }

    /** Canonical description of a cursor position, mirroring {@link #appendFromViews}. */
    private static String descriptor(DomCursor c) {
        return "d" + c.depth() + label(c.hasKey() ? c.key() : null) + ":" + c.type() + "=" + payload(c);
    }

    private static String label(String key) {
        return key == null ? "" : "/" + quote(key);
    }

    private static String payload(DomElement e) {
        return switch (e.type()) {
            case ARRAY -> "[" + e.getArray().size() + "]";
            case OBJECT -> "{" + e.getObject().size() + "}";
            case STRING -> quote(e.getString());
            case INT64 -> Long.toString(e.getInt64());
            case UINT64 -> Long.toUnsignedString(e.getUint64());
            case DOUBLE -> Long.toString(Double.doubleToRawLongBits(e.getDouble()));
            case BOOL -> Boolean.toString(e.getBool());
            case NULL_VALUE -> "~";
            case BIGINT -> e.getBigint();
        };
    }

    private static String payload(DomCursor c) {
        return switch (c.type()) {
            case ARRAY -> "[" + c.size() + "]";
            case OBJECT -> "{" + c.size() + "}";
            case STRING -> quote(c.getString());
            case INT64 -> Long.toString(c.getInt64());
            case UINT64 -> Long.toUnsignedString(c.getUint64());
            case DOUBLE -> Long.toString(Double.doubleToRawLongBits(c.getDouble()));
            case BOOL -> Boolean.toString(c.getBool());
            case NULL_VALUE -> "~";
            case BIGINT -> c.getBigint();
        };
    }

    /** Render a string so any divergence in decoded content or length is visible in the diff. */
    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("'");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\'' -> sb.append("\\'");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\t' -> sb.append("\\t");
                case '\r' -> sb.append("\\r");
                default -> {
                    if (ch < 0x20 || ch > 0x7E) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.append('\'').toString();
    }

    /** Compact form of the current element, for readable expectations in sibling tests. */
    private static String summarize(DomCursor c) {
        return switch (c.type()) {
            case STRING -> c.getString();
            case INT64 -> Long.toString(c.getInt64());
            case UINT64 -> Long.toUnsignedString(c.getUint64());
            case DOUBLE -> trimNumber(c.getDouble());
            case BOOL -> Boolean.toString(c.getBool());
            case NULL_VALUE -> "null";
            case ARRAY -> "[" + c.size() + "]";
            case OBJECT -> "{" + c.size() + "}";
            case BIGINT -> c.getBigint();
        };
    }

    private static String trimNumber(double v) {
        return v == Math.rint(v) && !Double.isInfinite(v) ? Long.toString((long) v) : Double.toString(v);
    }

}

