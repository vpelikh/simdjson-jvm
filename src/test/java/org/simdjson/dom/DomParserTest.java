package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.SimdjsonConstants;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the DOM API (issue #8): {@link DomParser}, {@link Document},
 * {@link DomElement}, {@link DomArray}, {@link DomObject} and {@link KeyValuePair}
 * end to end, through the real two-stage parser.
 */
class DomParserTest {

    private static final String DOC =
            "{\"a\":[1,2,{\"b\":true}],\"c\":\"hello\",\"d\":3.5,\"e\":null,\"f\":-42,\"g\":false}";

    // ------------------------------------------------------------------ basics

    @Test
    void parsesObjectRoot() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(DOC);
            assertEquals(ElementType.OBJECT, root.type());
            assertTrue(root.isObject());
            assertFalse(root.isArray());
            assertFalse(root.isNumber());
        }
    }

    @Test
    void parsesArrayRoot() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[1,2,3]");
            assertEquals(ElementType.ARRAY, root.type());
            assertTrue(root.isArray());
        }
    }

    @Test
    void invalidJsonReportsError() {
        try (DomParser parser = new DomParser()) {
            assertThrows(SimdjsonError.class, () -> parser.parse("{not json}"));
        }
    }

    @Test
    void truncatedJsonReportsError() {
        try (DomParser parser = new DomParser()) {
            assertThrows(SimdjsonError.class, () -> parser.parse("{\"a\":[1,2,"));
        }
    }

    @Test
    void throwsExceptionalValueAccess() {
        try (DomParser parser = new DomParser()) {
            // parse errors throw directly (SimdjsonError is a RuntimeException).
            assertThrows(SimdjsonError.class, () -> parser.parse("{bad}"));
        }
    }

    // ------------------------------------------------------------------ scalars

    @Test
    void readsScalarStrings() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(DOC);
            assertEquals("hello", root.atKey("c").getString());
            assertEquals(5, root.atKey("c").getStringLength());
            assertTrue(root.atKey("c").isString());
        }
    }

    @Test
    void readsStringWithEscapes() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"k\":\"a\\n\\\"b\\\\c\"}");
            assertEquals("a\n\"b\\c", root.atKey("k").getString());
        }
    }

    @Test
    void readsIntegers() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"neg\":-42,\"pos\":42,\"max\":9223372036854775807}");
            assertEquals(-42L, root.atKey("neg").getInt64());
            assertTrue(root.atKey("neg").isInt64());
            assertEquals(42L, root.atKey("pos").getInt64());
            assertEquals(9223372036854775807L, root.atKey("max").getInt64());
        }
    }

    @Test
    void isNumberPredicatesMatchCastability() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"neg\":-42,\"pos\":42,\"u\":18446744073709551615,\"d\":3.5}");

            DomElement neg = root.atKey("neg");
            DomElement pos = root.atKey("pos");
            DomElement u = root.atKey("u");
            DomElement d = root.atKey("d");

            // C++ is_<T>() reports whether get<T>() would succeed. A non-negative INT64 is
            // also readable as uint64_t and double; a UINT64 in int64 range is also int64_t;
            // any integer is a double.
            assertTrue(pos.isInt64());
            assertTrue(pos.isUint64());   // non-negative INT64 -> get_uint64() succeeds
            assertTrue(pos.isDouble());   // INT64 -> get_double() succeeds
            assertTrue(neg.isInt64());
            assertFalse(neg.isUint64());  // negative INT64 -> get_uint64() fails (NUMBER_OUT_OF_RANGE)
            assertTrue(neg.isDouble());   // INT64 -> get_double() succeeds

            assertTrue(u.isUint64());
            assertFalse(u.isInt64());     // UINT64 above Long.MAX_VALUE -> get_int64() fails
            assertTrue(u.isDouble());     // UINT64 -> get_double() succeeds

            assertTrue(d.isDouble());
            assertFalse(d.isInt64());
            assertFalse(d.isUint64());

            assertTrue(pos.isNumber());
            assertTrue(u.isNumber());
            assertTrue(d.isNumber());
        }
    }

    @Test
    void readsUint64() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"u\":18446744073709551615}");
            assertTrue(root.atKey("u").isUint64());
            assertEquals(-1L, root.atKey("u").getUint64());
            // Asking for a signed value out of range fails.
            assertThrows(SimdjsonError.class, root.atKey("u")::getInt64);
            assertEquals(ErrorCode.NUMBER_OUT_OF_RANGE,
                    assertThrows(SimdjsonError.class, root.atKey("u")::getInt64).error());
        }
    }

    @Test
    void readsDoubles() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"d\":3.5,\"n\":1e100}");
            assertTrue(root.atKey("d").isDouble());
            assertEquals(3.5, root.atKey("d").getDouble(), 1e-12);
            // Doubles are a distinct tape type; asking for int64 fails (matches C++ simdjson).
            DomElement intAsDouble = parser.parse("{\"d\":3.0}");
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, intAsDouble.atKey("d")::getInt64).error());
            assertEquals(3.0, intAsDouble.atKey("d").getDouble(), 1e-12);
        }
    }

    @Test
    void readsBooleans() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"t\":true,\"f\":false}");
            assertEquals(true, root.atKey("t").getBool());
            assertEquals(false, root.atKey("f").getBool());
            assertTrue(root.atKey("t").isBool());
            assertTrue(root.atKey("t").isBool());
            assertFalse(root.atKey("t").isNull());
        }
    }

    @Test
    void readsNull() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"n\":null}");
            DomElement n = root.atKey("n");
            assertEquals(ElementType.NULL_VALUE, n.type());
            assertTrue(n.isNull());
        }
    }

    @Test
    void bigIntegerWithNumberAsString() {
        try (DomParser parser = new DomParser()) {
            parser.numberAsString(true);
            DomElement root = parser.parse("{\"big\":123456789012345678901234567890}");
            assertTrue(root.atKey("big").isBigint());
            assertEquals("123456789012345678901234567890", root.atKey("big").getBigint());
        }
    }

    @Test
    void incorrectTypeErrors() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"s\":\"hi\",\"n\":5}");
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, root.atKey("s")::getInt64).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, root.atKey("n")::getString).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, root.atKey("s")::getArray).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, root.atKey("s")::getObject).error());
        }
    }

    // ------------------------------------------------------------------ arrays

    @Test
    void arraySizeAndIteration() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":[10,20,30]}");
            DomArray array = root.atKey("a").getArray();
            assertEquals(3, array.size());
            java.util.List<Long> got = new java.util.ArrayList<>();
            for (DomElement e : array) {
                got.add(e.getInt64());
            }
            assertEquals(java.util.List.of(10L, 20L, 30L), got);
        }
    }

    @Test
    void arrayAt() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[10,20,30]");
            assertEquals(10L, root.at(0).getInt64());
            assertEquals(30L, root.at(2).getInt64());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                    assertThrows(SimdjsonError.class, () -> root.at(3)).error());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                    assertThrows(SimdjsonError.class, () -> root.at(-1)).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> parser.parse("5").at(0)).error());
        }
    }

    @Test
    void emptyArray() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":[]}");
            DomArray array = root.atKey("a").getArray();
            assertEquals(0, array.size());
            assertFalse(array.iterator().hasNext());
            assertThrows(SimdjsonError.class, () -> array.at(0));
        }
    }

    @Test
    void nestedArrays() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":[[1,2],[3],[4,[5]]]}");
            DomArray outer = root.atKey("a").getArray();
            assertEquals(3, outer.size());
            assertEquals(5L, outer.at(2).getArray().at(1).getArray().at(0).getInt64());
        }
    }

    // ------------------------------------------------------------------ objects

    @Test
    void objectSizeAndIteration() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"x\":1,\"y\":2,\"z\":3}");
            DomObject obj = root.getObject();
            assertEquals(3, obj.size());
            java.util.List<String> keys = new java.util.ArrayList<>();
            for (KeyValuePair field : obj) {
                keys.add(field.key());
            }
            assertEquals(java.util.List.of("x", "y", "z"), keys);
        }
    }

    @Test
    void objectAtKey() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":1,\"b\":2}");
            assertEquals(1L, root.atKey("a").getInt64());
            assertEquals(2L, root.atKey("b").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> root.atKey("zzz")).error());
        }
    }

    @Test
    void objectAtKeyCaseInsensitive() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"Alpha\":1}");
            DomObject obj = root.getObject();
            assertEquals(1L, obj.atKeyCaseInsensitive("alpha").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> obj.atKeyCaseInsensitive("betta")).error());
        }
    }

    @Test
    void elementAtKeyCaseInsensitive() {
        try (DomParser parser = new DomParser()) {
            // Mirrors C++ element::at_key_case_insensitive: works on an object element and
            // throws INCORRECT_TYPE on a non-object.
            DomElement root = parser.parse("{\"Alpha\":1,\"arr\":[2]}");
            assertEquals(1L, root.atKeyCaseInsensitive("alpha").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> root.atKeyCaseInsensitive("beta")).error());
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class,
                            () -> root.atKey("arr").atKeyCaseInsensitive("x")).error());
        }
    }

    @Test
    void objectAtKeyCaseInsensitiveIsAsciiOnly() {
        try (DomParser parser = new DomParser()) {
            // The ASCII-only comparison must NOT fold non-ASCII characters. U+212A KELVIN
            // SIGN is folded to 'k' by Java's Unicode equalsIgnoreCase but not by the C++
            // strncasecmp logic this port mirrors. It appears first, so a Unicode fold would
            // match it for the lookup "k"; the ASCII-only comparison must skip it and match
            // the real "k" key (value 2).
            DomElement root = parser.parse("{\"\u212A\":1,\"k\":2}");
            DomObject obj = root.getObject();
            assertEquals(2L, obj.atKeyCaseInsensitive("k").getInt64());
        }
    }

    @Test
    void atKeyMatchesNonAsciiUtf8Keys() {
        try (DomParser parser = new DomParser()) {
            // atKey compares raw UTF-8 bytes against the tape (C++ key_equals memcmp), so a
            // multi-byte key whose char length differs from its byte length must still match.
            DomElement root = parser.parse("{\"caf\u00e9\":1,\"Cafe\":2}");
            DomObject obj = root.getObject();
            assertEquals(1L, obj.atKey("caf\u00e9").getInt64());
            assertEquals(2L, obj.atKey("Cafe").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> obj.atKey("\u00e9")).error());
        }
    }

    @Test
    void elementEqualityAndOrdering() {
        try (DomParser parser = new DomParser()) {
            // Mirrors C++ element::operator== / operator<: equality by tape position, and a
            // total order by position (element within a document).
            DomElement root = parser.parse("{\"a\":1,\"b\":[2,3],\"c\":4}");
            DomObject obj = root.getObject();
            DomElement a = obj.atKey("a");
            DomElement aAgain = obj.atKey("a");
            DomElement c = obj.atKey("c");
            // Same JSON item reached via two lookups compares equal.
            assertEquals(a, aAgain);
            assertEquals(a.hashCode(), aAgain.hashCode());
            // Different items are not equal.
            assertNotEquals(a, c);
            // Ordering follows tape position: "a" precedes "c".
            assertTrue(a.compareTo(c) < 0);
            assertTrue(c.compareTo(a) > 0);
            assertEquals(0, a.compareTo(aAgain));
        }
    }

    @Test
    void emptyObject() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":{}}");
            DomObject obj = root.atKey("a").getObject();
            assertEquals(0, obj.size());
            assertFalse(obj.iterator().hasNext());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> obj.atKey("x")).error());
        }
    }

    @Test
    void objectKeyWithEscapes() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\\nb\":1}");
            assertEquals(1L, root.atKey("a\nb").getInt64());
        }
    }

    @Test
    void atKeyLongKeysAcrossSimdBoundary() {
        try (DomParser parser = new DomParser()) {
            // Keys longer than the preferred SIMD vector length force the vectorized
            // key-compare loop in TapeRef plus its scalar tail.
            String longKey = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-"
                    + "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"; // 112 chars
            DomElement root = parser.parse("{\"" + longKey + "\":7}");
            assertEquals(7L, root.atKey(longKey).getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> root.atKey(longKey + "x")).error());
            assertEquals(7L, root.atKeyCaseInsensitive(longKey.toUpperCase()).getInt64());
        }
    }

    // ------------------------------------------------------------------ json pointer

    @Test
    void atPointerNavigation() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":[{\"b\":{\"c\":7}}]}");
            assertEquals(7L, root.atPointer("/a/0/b/c").getInt64());
            assertEquals(7L, root.atPointer("/a/0/b/c").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/a/0/b/x")).error());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/a/5")).error());
        }
    }

    @Test
    void atPointerEscapes() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a/b\":{\"c~d\":1}}");
            assertEquals(1L, root.atPointer("/a~1b/c~0d").getInt64());
            // A literal '~' not followed by 0 or 1 is invalid.
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/a~2")).error());
        }
    }

    @Test
    void atPointerOnArrayWithFieldNameIsIncorrectType() {
        // C++ array::at_pointer propagates INCORRECT_TYPE from
        // parse_json_pointer_array_index when the token is a field name, not an index.
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[10,20]");
            assertEquals(ErrorCode.INCORRECT_TYPE,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/foo")).error());
        }
    }

    @Test
    void atPointerLeadingZeroIndexInvalid() {
        // A leading '0' followed by more digits is invalid, per C++ jsonpathutil.
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[10,20]");
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/01")).error());
        }
    }

    @Test
    void atPointerUnsignedArrayIndexBoundary() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[10,20]");
            // The array index is parsed as an unsigned 64-bit value (C++ size_t), so an index
            // above Long.MAX_VALUE (e.g. 2^63, "9223372036854775808") is a legitimate, huge
            // index rather than an overflow; the array is simply too short, hence
            // INDEX_OUT_OF_BOUNDS just like any other out-of-range index.
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/9223372036854775808")).error());
            // Long.MAX_VALUE itself is also a valid (huge) index: INDEX_OUT_OF_BOUNDS.
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/9223372036854775807")).error());
        }
    }

    @Test
    void atPointerDashIndexOutOfBounds() {
        // '-' means "append position", which we don't support.
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[10,20]");
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/-")).error());
        }
    }

    @Test
    void atPointerEmptyReturnsSelf() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":1}");
            assertTrue(root.atPointer("").isObject());
        }
    }

    @Test
    void atPointerOnScalar() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("5");
            assertEquals(5L, root.atPointer("").getInt64());
            // A well-formed pointer on a primitive is NO_SUCH_FIELD (issue 2154)...
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/a")).error());
            // ...but a malformed pointer is INVALID_JSON_POINTER.
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("a")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> root.atPointer("/a~2")).error());
        }
    }

    // ------------------------------------------------------------------ parse into document

    @Test
    void parseIntoTargetDocument() {
        try (DomParser parser = new DomParser()) {
            Document target = new Document();
            try {
                DomElement root = parser.parseIntoDocument(target, "{\"a\":1}");
                assertEquals(1L, root.atKey("a").getInt64());
            } finally {
                target.close();
            }
        }
    }

    @Test
    void capacityAndMaxCapacity() {
        try (DomParser parser = new DomParser(4096)) {
            assertEquals(4096, parser.maxCapacity());
            parser.parse(DOC);
            assertTrue(parser.capacity() >= DOC.length());
            parser.close();
        }
    }

    /**
     * Mirror of the C++ {@code failed_allocate_then_parse} ({@code tests/dom/errortests.cpp}),
     * which pins that a failed {@code allocate()} must not keep a half-built implementation
     * behind. On a fresh parser an invalid {@code max_depth} must return CAPACITY and
     * leave no implementation behind: capacity stays 0 and max_depth reports
     * DEFAULT_MAX_DEPTH — reached through the {@code implementation == null} ternaries of
     * {@code parser::capacity()} / {@code parser::max_depth()}, i.e.
     * {@link DomParser#capacity()} / {@link DomParser#maxDepth()} — so the next parse starts
     * over at the default depth instead of skipping reallocation and running stage 2 without
     * its open_containers stack. An already-allocated parser keeps its capacity and stacks
     * through a rejected realloc. Upstream pins this through the public API probes only, so
     * nothing below touches {@code implementation()}.
     *
     * <p>Error-code mapping: C++ {@code parser.allocate(cap, depth)} returns an error_code,
     * like {@link DomParser#allocate(long, long)}, so this mirrors ASSERT_ERROR with an
     * assertEquals on the returned code rather than {@code assertThrows(...).error()} (which
     * this file uses for the throwing value APIs). Upstream sweeps bad depths
     * {@code {0, SIMDJSON_MAX_DEPTH + 1}}; both legs are swept here verbatim — an explicitly
     * requested depth of 0 is refused by the hoisted {@code max_depth == 0} clause (widened
     * to {@code <= 0} for signed longs) of {@link DomParser#allocate(long, long)} before any
     * implementation is created, exactly like upstream's unconditional {@code set_max_depth()}
     * call inside {@code create_dom_parser_implementation}. No caller expresses "unset" as
     * zero: default construction and internal reallocation read the depth through
     * {@link DomParser#maxDepth()}, which resolves an unset depth to DEFAULT_MAX_DEPTH just
     * like the C++ default function parameter does.
     */
    @Test
    void failedAllocateThenParse() {
        final String json = "[1,2,3]";
        final String scalar = "1";
        long[] badDepths = {0, SimdjsonConstants.SIMDJSON_MAX_DEPTH + 1};
        for (long badDepth : badDepths) {
            try (DomParser parser = new DomParser()) {
                // ASSERT_ERROR( parser.allocate(1024, bad_depth), CAPACITY )
                assertEquals(ErrorCode.CAPACITY, parser.allocate(1024, badDepth),
                        "bad depth " + badDepth);
                // ASSERT_EQUAL( parser.capacity(), 0 ): the half-built implementation must be
                // dropped, not kept with buffers partially initialised.
                assertEquals(0, parser.capacity(), "bad depth " + badDepth);
                // ASSERT_EQUAL( parser.max_depth(), DEFAULT_MAX_DEPTH ): reported through the
                // null-implementation branch, exactly as C++ parser::max_depth().
                assertEquals(SimdjsonConstants.DEFAULT_MAX_DEPTH, parser.maxDepth(),
                        "bad depth " + badDepth);
                // ASSERT_SUCCESS on both follow-up parses: the next parse() rebuilds from
                // scratch at the default depth instead of writing open_containers[0] through
                // a missing stack.
                DomElement doc = parser.parse(json);
                assertEquals(3, doc.getArray().size());
                assertEquals(2L, doc.at(1).getInt64());
                assertEquals(1L, parser.parse(scalar).getInt64());
            }
        }
        // "A parser that was already allocated keeps its settings."
        for (long badDepth : badDepths) {
            try (DomParser parser = new DomParser()) {
                assertEquals(ErrorCode.SUCCESS, parser.allocate(1024, 16));
                assertEquals(ErrorCode.CAPACITY, parser.allocate(1024, badDepth),
                        "bad depth " + badDepth);
                assertEquals(1024, parser.capacity(), "bad depth " + badDepth);
                assertEquals(16, parser.maxDepth(), "bad depth " + badDepth);
                // The previous stacks survived the rejected realloc: stage 2 still runs.
                assertEquals(3, parser.parse(json).getArray().size());
            }
        }
    }

    /**
     * The same {@code failed_allocate_then_parse} case: its reset-after-failed-create
     * guard also covers failures other than the depth sweep — in C++ any error from
     * {@code create_dom_parser_implementation} resets the implementation. A rejected capacity
     * above {@code SIMDJSON_MAXSIZE_BYTES} with an otherwise valid depth exercises the same
     * drop: the created backend has already committed its stage-2 stack when set_capacity
     * fails, so keeping it would strand a parser whose reported depth disagrees with a fresh
     * one. Asserted state matches upstream's post-failure contract (fresh observations, then
     * a successful parse at the default depth).
     */
    @Test
    void failedCreateOnBadCapacityLeavesFreshParser() {
        try (DomParser parser = new DomParser()) {
            long badCapacity = SimdjsonConstants.SIMDJSON_MAXSIZE_BYTES + 1;
            assertEquals(ErrorCode.CAPACITY, parser.allocate(badCapacity, 16));
            // Fresh-parser observations, same ternary path as the upstream asserts.
            assertEquals(0, parser.capacity());
            assertEquals(SimdjsonConstants.DEFAULT_MAX_DEPTH, parser.maxDepth());
            assertEquals(3, parser.parse("[1,2,3]").getArray().size());
        }
    }

    /**
     * The {@code bad_depth == 0} leg upstream sweeps inside {@code failed_allocate_then_parse}
     * gets its own test here only for the extra post-condition: an explicitly requested zero
     * is rejected with CAPACITY at both surfaces the C++ reaches it — the dom::parser facade
     * and the backend setter — and neither keeps a half-configured buffer (this is where the
     * port used to heal 0 to DEFAULT_MAX_DEPTH instead; see DomParserImpl.setMaxDepth and
     * VectorDomParserImplTest for the single validation gate).
     */
    @Test
    void explicitZeroDepthIsRejected() {
        try (DomParser parser = new DomParser()) {
            assertEquals(ErrorCode.CAPACITY, parser.allocate(1024, 0));
            // Rejected before any allocation: fresh-parser observations, then normal use.
            assertEquals(0, parser.capacity());
            assertEquals(SimdjsonConstants.DEFAULT_MAX_DEPTH, parser.maxDepth());
            assertEquals(3, parser.parse("[1,2,3]").getArray().size());
            assertEquals(1L, parser.parse("1").getInt64());
        }
        // An already-allocated parser keeps capacity and depth through the rejection,
        // exactly like the keep-settings loop of failed_allocate_then_parse.
        try (DomParser parser = new DomParser()) {
            assertEquals(ErrorCode.SUCCESS, parser.allocate(1024, 16));
            assertEquals(ErrorCode.CAPACITY, parser.allocate(1024, 0));
            assertEquals(1024, parser.capacity());
            assertEquals(16, parser.maxDepth());
            assertEquals(3, parser.parse("[1,2,3]").getArray().size());
        }
    }

    @Test
    void parseFromByteArray() {
        try (DomParser parser = new DomParser()) {
            byte[] bytes = "{\"a\":7}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            DomElement root = parser.parse(bytes);
            assertEquals(7L, root.atKey("a").getInt64());
        }
    }

    @Test
    void parseFromPaddedInput() {
        try (DomParser parser = new DomParser()) {
            try (org.simdjson.PaddedInput input = org.simdjson.PaddedInput.of("{\"a\":9}".getBytes())) {
                DomElement root = parser.parse(input);
                assertEquals(9L, root.atKey("a").getInt64());
            }
        }
    }

    @Test
    void bigNumberSucceedsAsDouble() {
        // A double without a fraction or exponent is treated as a double by the parser when
        // it fits, but a huge exponent keeps it a double rather than failing.
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[1e308]");
            assertTrue(root.at(0).isDouble());
            assertEquals(1e308, root.at(0).getDouble());
        }
    }

    @Test
    void nestedObjectLookup() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":{\"b\":{\"c\":{\"d\":\"deep\"}}}}");
            assertEquals("deep", root.atKey("a").atKey("b")
                    .atKey("c").atKey("d").getString());
        }
    }

    // ------------------------------------------------------------------ json path

    @Test
    void atPathNavigates() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":{\"b\":[{\"c\":7}]}}");
            assertEquals(7L, root.atPath("$.a.b[0].c").getInt64());
            // Bracket-quoted keys resolve under at_path too since upstream PR #3038: the
            // JSONPointer conversion reads ['a'] as the key a (quotes removed), like
            // get_next_key_and_json_path always did for the wildcard lane. It used to copy
            // the brackets verbatim and look up a key literally spelled "'a'".
            assertEquals(7L, root.atPath("['a']['b'][0]['c']").getInt64());
            // Without '$' the path must still start with '.' or '['.
            assertEquals(7L, root.atPath(".a.b[0].c").getInt64());
            // A bare leading key (not prefixed by '.', '[' or '$') is malformed.
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> root.atPath("a.b[0].c")).error());
        }
    }

    @Test
    void atPathOnArrayIndex() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[[1,2],[3,4]]");
            assertEquals(3L, root.atPath("$[1][0]").getInt64());
            assertEquals(4L, root.atPath("[1][1]").getInt64());
        }
    }

    @Test
    void atPathMalformedReturnsError() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":1}");
            // Not a valid JSONPath (no . or [ after the root).
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> root.atPath("a.b")).error());
            // Unmatched bracket.
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> root.atPath("$[a")).error());
        }
    }

    /**
     * Mirror of the C++ {@code quoted_key_in_at_path} (dom/json_path_tests.cpp, upstream PR
     * #3038): at_path() converts the path with json_path_to_pointer_conversion, which copied
     * the quotes of a bracket-quoted key into the pointer, so $['a']['b'] looked up the keys
     * 'a' and 'b' with their quotes: a document holding such a key answered the query, and
     * the key a was missed. A quoted key now needs its closing quote with the ']' right after
     * it, malformed quoting stays INVALID_JSON_POINTER, and an unquoted bracket key
     * ($[a][b]) is still the key as written.
     */
    @Test
    void quotedKeyInAtPath() {
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse(
                    "{\"a\":{\"b\":1,\"c/d\":2,\"e~f\":3},\"'a'\":{\"'b'\":9}}");
            for (String path : new String[]{"$['a']['b']", "$[\"a\"][\"b\"]", "$.a['b']",
                    "$['a'].b", "$[\"a\"].b"}) {
                assertEquals(1L, doc.atPath(path).getInt64(), path);
            }
            // ~ and / inside a quoted key keep escaping like any other key segment.
            assertEquals(2L, doc.atPath("$['a']['c/d']").getInt64());
            assertEquals(3L, doc.atPath("$['a']['e~f']").getInt64());
            assertTrue(doc.atPath("$['a']").isObject());
            // The quotes are not part of the key: a key holding quotes is reached by quoting it.
            assertEquals(9L, doc.atPath("$[\"'a'\"][\"'b'\"]").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc.atPath("$['a']['x']")).error());
            // A quoted key needs its closing quote and the ] right after it.
            for (String path : new String[]{"$['a']['b", "$['a'", "$['a'x]"}) {
                assertEquals(ErrorCode.INVALID_JSON_POINTER,
                        assertThrows(SimdjsonError.class, () -> doc.atPath(path)).error(), path);
            }
            // An unquoted bracket key is still the key as written.
            assertEquals(1L, doc.atPath("$[a][b]").getInt64());
        }
    }

    /**
     * Mirror of upstream recognizing {@code $} as the JSONPath root selector
     * (dom/json_path_tests.cpp: the run_success_test entries for {@code "$"} and the flipped
     * assertion in json_path_with_wildcard, which used to expect INVALID_JSON_POINTER from
     * a lone {@code $}). The root selector names the value it is applied to over every
     * document type, singletons through at_path_with_wildcard included, and paths keep
     * resolving off the returned root.
     */
    @Test
    void rootSelectorNamesRoot() {
        try (DomParser parser = new DomParser()) {
            for (String json : new String[]{"{\"answer\":42}", "[1,2]", "42", "true", "null"}) {
                DomElement doc = parser.parse(json);
                assertEquals(json, doc.atPath("$").toJsonString(), json);
                java.util.List<DomElement> values = doc.atPathWithWildcard("$");
                assertEquals(1, values.size(), json);
                assertEquals(json, values.get(0).toJsonString(), json);
            }
            // Upstream's flipped json_path_with_wildcard assertion: an object answers $ with
            // itself, not with INVALID_JSON_POINTER anymore. (A further parser.parse would
            // invalidate this document, so everything below lives off doc or reparses last.)
            DomElement doc = parser.parse("{\"a\":{\"b\":1},\"c\":[1,2]}");
            assertTrue(doc.atPathWithWildcard("$").get(0).isObject());
            // Queries resolve off the root singleton, chained through $ itself.
            assertEquals(1L, doc.atPath("$").atPath("$.a.b").getInt64());
            assertEquals(1L, doc.atPath("$.a").atPath("$").atPath("$.b").getInt64());
            assertEquals(java.util.List.of(1L), walkValues(doc.atPath("$"), "$.a.b"));
            // Container views accept $ too: upstream's object/array::at_path_with_wildcard
            // delegate to the element lane that short-circuits $.
            assertEquals(1, doc.getObject().atPathWithWildcard("$").size());
            DomElement arr = parser.parse("[1,2]");
            assertEquals(1, arr.getArray().atPathWithWildcard("$").size());
            assertEquals(2L, arr.getArray().atPath("$").getArray().at(1).getInt64());
        }
    }

    @Test
    void atPathWithWildcardObjectValues() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":1,\"b\":2,\"c\":3}");
            java.util.List<Long> got = new java.util.ArrayList<>();
            for (DomElement e : root.atPathWithWildcard("$.*")) {
                got.add(e.getInt64());
            }
            assertEquals(java.util.List.of(1L, 2L, 3L), got);

            // Nested wildcard across object keys.
            DomElement nested = parser.parse("{\"x\":{\"u\":1,\"v\":2},\"y\":{\"w\":3}}");
            java.util.List<Long> got2 = new java.util.ArrayList<>();
            for (DomElement e : nested.atPathWithWildcard("$.*.*")) {
                got2.add(e.getInt64());
            }
            assertEquals(java.util.List.of(1L, 2L, 3L), got2);
        }
    }

    @Test
    void atPathWithWildcardArrayValues() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("[10,20,30]");
            java.util.List<Long> got = new java.util.ArrayList<>();
            for (DomElement e : root.atPathWithWildcard("$[*]")) {
                got.add(e.getInt64());
            }
            assertEquals(java.util.List.of(10L, 20L, 30L), got);

            // Field-name access through a wildcard.
            DomElement nested = parser.parse("[{\"a\":1},{\"a\":2},{\"b\":3}]");
            java.util.List<Long> got2 = new java.util.ArrayList<>();
            for (DomElement e : nested.atPathWithWildcard("$[*].a")) {
                got2.add(e.getInt64());
            }
            assertEquals(java.util.List.of(1L, 2L), got2);
        }
    }

    @Test
    void atPathWithWildcardBracketQuotedKey() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":{\"b\":1,\"c\":2}}");
            // Bracket-quoted keys resolve through at_path_with_wildcard (where the quotes
            // are stripped by get_next_key_and_json_path) like the C++ json_path_tests
            // ($["address"].*), and since upstream PR #3038 plain at_path strips them too:
            // both lanes read $['a'] as the key a (see quotedKeyInAtPath).
            java.util.List<Long> got = new java.util.ArrayList<>();
            for (DomElement e : root.atPathWithWildcard("$['a'].*")) {
                got.add(e.getInt64());
            }
            assertEquals(java.util.List.of(1L, 2L), got);

            java.util.List<Long> got2 = new java.util.ArrayList<>();
            for (DomElement e : root.atPathWithWildcard("$[\"a\"][*]")) {
                got2.add(e.getInt64());
            }
            assertEquals(java.util.List.of(1L, 2L), got2);

            // Upstream PR #2968: without a trailing wildcard the tail is split into steps too,
            // so the bracket-quoted key resolves where it used to look up 'b' with its quotes.
            assertEquals(java.util.List.of(1L), walkValues(root, "$['a']['b']"));
            assertEquals(java.util.List.of(2L), walkValues(root, "$[\"a\"][\"c\"]"));
        }
    }

    @Test
    void atPathWithWildcardOnScalarReturnsEmpty() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("5");
            assertEquals(0, root.atPathWithWildcard("$[*]").size());
        }
    }

    /** Collects the int64 payloads of a wildcard walk result. */
    private static java.util.List<Long> walkValues(DomElement root, String path) {
        java.util.List<Long> got = new java.util.ArrayList<>();
        for (DomElement e : root.atPathWithWildcard(path)) {
            got.add(e.getInt64());
        }
        return got;
    }

    /**
     * Mirror of the C++ {@code wildcard_skip_nonmatching_elements_issue_2906}
     * (ondemand_wildcard_tests.cpp), exercised through the DOM wildcard walk that shares the
     * same step parser: branches that do not match the rest of the path are skipped instead of
     * aborting the walk, and bracketed array index segments ({@code [0]}, {@code [12]}) now parse
     * as steps, so shapes like {@code $[0][*]} yield matches where they previously failed with
     * INVALID_JSON_POINTER.
     */
    @Test
    void wildcardSkipsNonMatchingElements() {
        try (DomParser parser = new DomParser()) {
            // 1. Missing field in array wildcard: elements without "id" are skipped.
            assertEquals(java.util.List.of(1L, 3L, 4L), walkValues(
                    parser.parse("{\"items\":[{\"id\":1},{\"other\":2},{\"id\":3},{\"id\":4}]}"),
                    "$.items[*].id"));

            // 2. Missing field in object wildcard: fields without "id" are skipped.
            assertEquals(java.util.List.of(1L, 3L), walkValues(
                    parser.parse("{\"k1\":{\"id\":1},\"k2\":{\"other\":2},\"k3\":{\"id\":3}}"),
                    "$.*.id"));

            // 3. Deeper missing field: $.items[*].a.b where one "a" is {} or scalar.
            assertEquals(java.util.List.of(1L, 4L), walkValues(
                    parser.parse("{\"items\":[{\"a\":{\"b\":1}},{\"a\":{}},{\"a\":123},{\"a\":{\"b\":4}}]}"),
                    "$.items[*].a.b"));

            // 4. Scalar and array elements in array wildcard with field path.
            assertEquals(java.util.List.of(1L, 3L), walkValues(
                    parser.parse("{\"items\":[{\"id\":1},42,[1,2],{\"id\":3}]}"),
                    "$.items[*].id"));

            // 5. Array index after wildcard: $.items[*][0] skips empty arrays and non-arrays.
            assertEquals(java.util.List.of(10L, 30L), walkValues(
                    parser.parse("{\"items\":[[10,20],[],{\"not\":\"array\"},[30,40]]}"),
                    "$.items[*][0]"));

            // 6. Missing field before wildcard: an empty result, not an error.
            assertEquals(0, parser.parse("{\"items\":[{\"id\":1}]}")
                    .atPathWithWildcard("$.missing[*].id").size());

            // 7. Plain index segments: $.matrix[0][1].
            assertEquals(java.util.List.of(20L), walkValues(
                    parser.parse("{\"matrix\":[[10,20],[30,40]]}"), "$.matrix[0][1]"));

            // Bracketed index immediately followed by a wildcard: $[0][*] and $.a[0][*] must
            // resolve the index step (the get_next_key_and_json_path [digits] branch) instead of
            // reporting the segment as malformed.
            assertEquals(java.util.List.of(1L, 2L), walkValues(
                    parser.parse("[[1,2],[3,4]]"), "$[0][*]"));
            assertEquals(java.util.List.of(10L, 20L), walkValues(
                    parser.parse("{\"a\":[[10,20],[30]]}"), "$.a[0][*]"));
        }
    }

    /**
     * Mirror of the C++ {@code wildcard_index_segment_validation} (ondemand_wildcard_tests.cpp):
     * bracketed index segments follow the same rules as JSON pointers — no leading zeros, and an
     * index beyond the range reports INDEX_OUT_OF_BOUNDS. Out of bounds / malformed indexes below
     * a wildcard yield an empty result instead of an error.
     */
    @Test
    void wildcardIndexSegmentValidation() {
        final String json = "{\"a\":[10,20,30],\"items\":[{\"a\":[1,2]},{\"a\":[3]}]}";
        try (DomParser parser = new DomParser()) {
            assertEquals(java.util.List.of(20L), walkValues(parser.parse(json), "$.a[1]"));
            // Leading zeros remain invalid pointers on the plain lane…
            assertEquals(ErrorCode.INVALID_JSON_POINTER, assertThrows(SimdjsonError.class,
                    () -> parser.parse(json).atPathWithWildcard("$.a[01]")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER, assertThrows(SimdjsonError.class,
                    () -> parser.parse(json).atPathWithWildcard("$.a[007]")).error());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS, assertThrows(SimdjsonError.class,
                    () -> parser.parse(json).atPathWithWildcard("$.a[3]")).error());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS, assertThrows(SimdjsonError.class,
                    () -> parser.parse(json).atPathWithWildcard("$.a[18446744073709551616]")).error());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS, assertThrows(SimdjsonError.class,
                    () -> parser.parse(json).atPathWithWildcard("$.a[18446744073709551618]")).error());
            assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS, assertThrows(SimdjsonError.class,
                    () -> parser.parse(json).atPathWithWildcard("$.a.18446744073709551618")).error());
            // …but are skipped when reached through a wildcard, yielding no matches.
            assertEquals(java.util.List.of(2L), walkValues(parser.parse(json), "$.items[*].a[1]"));
            assertEquals(0, parser.parse(json).atPathWithWildcard("$.items[*].a[01]").size());
            assertEquals(0, parser.parse(json)
                    .atPathWithWildcard("$.items[*].a[18446744073709551617]").size());
            assertEquals(0, parser.parse(json).atPathWithWildcard("$.a[9][*]").size());
        }
    }

    /**
     * Mirror of the C++ {@code wildcard_key_with_slash_or_tilde} (dom/json_path_tests.cpp):
     * keys containing {@code /} or {@code ~} must be escaped when a segment before a wildcard
     * becomes a JSON pointer step ({@code ~} to {@code ~0}, {@code /} to {@code ~1}), exactly as
     * at_path already does for the same keys. An unescaped {@code /} made {@code $.a/b.*} resolve
     * through "a" then "b" instead of the key "a/b", and an unescaped {@code ~} made the step an
     * invalid pointer, silently matching nothing.
     */
    @Test
    void wildcardKeyWithSlashOrTilde() {
        final String json =
                "{\"a\":{\"b\":{\"nested\":1}},\"a/b\":{\"x\":2},\"m~n\":{\"y\":3}}";
        try (DomParser parser = new DomParser()) {
            // Must match the key "a/b", not descend into {"a":{"b":...}}.
            assertEquals(java.util.List.of(2L), walkValues(parser.parse(json), "$.a/b.*"));
            assertEquals(java.util.List.of(2L), walkValues(parser.parse(json), "$['a/b'].*"));
            assertEquals(java.util.List.of(3L), walkValues(parser.parse(json), "$.m~n.*"));
        }
    }

    /**
     * Mirror of the C++ {@code star_in_final_segment} (dom/json_path_tests.cpp, upstream PR
     * #2963): a {@code *} inside the final segment is part of the key, as in at_path and
     * On-Demand. It used to be reported as INVALID_JSON_POINTER because the path parser looped
     * once more on the empty remainder, and the walker dropped a scalar match when a segment
     * consumed the path ({@code $.foo*}, {@code $['b*']}) instead of naming that node. A quoted
     * {@code '*'} is still the wildcard, and a truncated bracket is still invalid.
     */
    @Test
    void starInFinalSegment() {
        final String json = "{\"a\":{\"b*\":{\"c\":7}},\"foo*\":9,\"d\":[{\"b*\":2},{\"b*\":3},{\"x\":4}]}";
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse(json);
            assertEquals(7L, doc.atPath("$.a.b*.c").getInt64());
            assertEquals(9L, doc.atPath("$.foo*").getInt64());

            java.util.List<DomElement> values = doc.atPathWithWildcard("$.a.b*");
            assertEquals(1, values.size());
            assertEquals(7L, values.get(0).atPath("$.c").getInt64());

            values = doc.atPathWithWildcard("$.a['b*']");
            assertEquals(1, values.size());
            assertEquals(7L, values.get(0).atPath("$.c").getInt64());

            assertEquals(java.util.List.of(7L), walkValues(doc, "$.a.b*.c"));
            assertEquals(java.util.List.of(9L), walkValues(doc, "$.foo*"));
            assertEquals(java.util.List.of(2L, 3L), walkValues(doc, "$.d[*]['b*']"));

            // A quoted '*' is the wildcard, matching On-Demand, so this is every child.
            assertEquals(3, doc.atPathWithWildcard("$['*']").size());
            assertEquals(3, doc.atPathWithWildcard("$.*").size());

            // A key that is not present is an empty match, not a parse error.
            assertEquals(0, doc.atPathWithWildcard("$.missing*").size());

            // A truncated bracket after a real key is still a parse error.
            assertEquals(ErrorCode.INVALID_JSON_POINTER, assertThrows(SimdjsonError.class,
                    () -> doc.atPathWithWildcard("$.d[*]['b*'][")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER, assertThrows(SimdjsonError.class,
                    () -> doc.atPathWithWildcard("$.d[*]['b")).error());
        }
    }

    /**
     * Mirror of the C++ {@code quoted_key_after_last_wildcard} (dom/json_path_tests.cpp,
     * upstream PR #2968): a bracket-quoted key is the key without its quotes after the last
     * wildcard too, as before a wildcard and in On-Demand. The rest of the path used to be
     * converted as a whole, so {@code $.d[*]['b']} looked for the key {@code 'b'} (quotes
     * included) and silently matched nothing.
     */
    @Test
    void quotedKeyAfterLastWildcard() {
        final String json = "{\"d\":[{\"b\":1},{\"b\":2}],\"a\":{\"b/c\":{\"e\":3}}}";
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse(json);
            for (String path : new String[]{"$.d[*]['b']", "$.d[*][\"b\"]", "$[*][*]['b']"}) {
                assertEquals(java.util.List.of(1L, 2L), walkValues(doc, path), path);
            }
            for (String path : new String[]{"$['a']['b/c'].e", "$.a['b/c']['e']", "$[\"a\"].b/c[\"e\"]"}) {
                assertEquals(java.util.List.of(3L), walkValues(doc, path), path);
            }
            // Without a wildcard, a missing key is still an error.
            assertEquals(ErrorCode.NO_SUCH_FIELD, assertThrows(SimdjsonError.class,
                    () -> doc.atPathWithWildcard("$['a']['x']")).error());
        }
    }
}