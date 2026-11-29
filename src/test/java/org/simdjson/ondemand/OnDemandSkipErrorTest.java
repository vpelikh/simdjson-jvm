package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Pins that a malformed value cannot escape a skipped container, mirroring
 * tests/ondemand/ondemand_object_error_tests.cpp {@code object_not_starting_with_key_
 * error}, {@code skip_value_followed_by_colon_error}, {@code skip_missing_value_error},
 * {@code lookup_after_missing_value_error}, {@code skip_after_missing_comma_error} and
 * {@code skip_object_after_comma}, plus the stream/misc shapes covered alongside them.
 *
 * <p>Where upstream documents a depth reset and continues serving recoverable codes, this backend
 * follows its established contract that a fatal walk error poisons the shared iterator (see
 * {@code ValueIterator.recordWalkError}); assertions there require “some error”, exactly as the
 * C++ harness writes {@code ASSERT_TRUE(... != SUCCESS)}.
 */
class OnDemandSkipErrorTest {

    // ---- object_not_starting_with_key_error -------------------------------------------------

    private static final String[] NON_KEY_FIRSTS = {"4", "true", "null", "[1]", "{}"};

    @Test
    void objectsNotStartingWithAKeyFailOnEntry() {
        for (String first : NON_KEY_FIRSTS) {
            String json = "{\"a\":{" + first + ",\"b\":\"inner\"},\"b\":\"outer\"}";
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(json);
                assertEquals(ErrorCode.TAPE_ERROR,
                        assertThrows(SimdjsonError.class, () -> doc.atKey("a").getObject()).error(),
                        () -> "entering {\"" + first + "\":...} must be a tape error");
            }
        }
    }

    @Test
    void stringFirstObjectEntersButFailsOnTheMissingColon() {
        String json = "{\"a\":{\"x\",\"b\":\"inner\"},\"b\":\"outer\"}";
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(json);
            OnDemandObject a = doc.atKey("a").getObject(); // string first token: accepted
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> a.atKey("b")).error());
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> doc.atKey("b").getString()).error());
        }
    }

    @Test
    void nestedBadObjectPoisonsParentLookups() {
        for (String first : NON_KEY_FIRSTS) {
            String nested = "{\"p\":{\"a\":{" + first + ",\"b\":\"inner\"},\"b\":\"middle\"},\"b\":\"outer\"}";
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(nested);
                OnDemandObject p = doc.atKey("p").getObject();
                assertEquals(ErrorCode.TAPE_ERROR,
                        assertThrows(SimdjsonError.class, () -> p.atKey("a").getObject()).error());
                assertTrue(throwsSomeError(() -> doc.atKey("b").getString()),
                        "after abandoning the child, the parent lookup cannot return data");
            }
        }
        String nestedStr = "{\"p\":{\"a\":{\"x\",\"b\":\"inner\"},\"b\":\"middle\"},\"b\":\"outer\"}";
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(nestedStr);
            OnDemandObject a = doc.atKey("p").getObject().atKey("a").getObject();
            assertTrue(throwsSomeError(() -> a.atKey("b")), "the missing colon must surface");
            assertTrue(throwsSomeError(() -> doc.atKey("b").getString()));
        }
    }

    @Test
    void rawCopyOfMalformedContainerSpanIsRejected() {
        // The upstream raw_json lane parses fields while copying the span, so every shape above
        // fails there too; mirror the rejection.
        for (String first : new String[] {"4", "true", "null", "\"x\"", "[1]", "{}"}) {
            String json = "{\"a\":{" + first + ",\"b\":\"inner\"},\"b\":\"outer\"}";
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(json);
                assertTrue(throwsSomeError(() -> doc.atKey("a").rawJson()),
                        () -> "raw copy of {" + first + ",...} must not succeed");
            }
        }
    }

    // ---- skip_value_followed_by_colon_error ---------------------------------------------------

    @Test
    void stringValueFollowedByColonIsNotTakenForAKey() {
        String[] texts = {
                "{\"p\":{\"k\":\"v\":1},\"b\":\"WRONG\"}",   // object: "value": stray colon
                "{\"p\":{\"a\":{\"x\":\"v\":1}},\"b\":\"WRONG\"}", // nested object
                "{\"p\":{\"a\":[\"v\":1]},\"b\":\"WRONG\"}",  // array starting with bad pair
                "{\"p\":{\"a\":[1,\"v\":1]},\"b\":\"WRONG\"}", // ... read in part
        };
        for (int t = 0; t < texts.length; t++) {
            final int kind = t;
            for (String key : new String[] {"b", "zz"}) {
                try (OnDemandParser parser = new OnDemandParser()) {
                    OnDemandDocument doc = parser.iterate(texts[t]);
                    OnDemandObject p = doc.atKey("p").getObject();
                    switch (kind) {
                        case 0 -> p.atKey("k");
                        case 1 -> p.atKey("a").getObject().atKey("x");
                        case 2 -> p.atKey("a").getArray();
                        default -> {
                            Iterator<OnDemandValue> it = p.atKey("a").getArray().iterator();
                            assertEquals(1L, it.next().getInt64());
                            it.next(); // the string element dereferences fine
                        }
                    }
                    assertTrue(throwsSomeError(() -> p.atKey(key).getString()),
                            () -> "lookups after `" + texts[kind] + "` must not leak WRONG");
                }
            }
        }
    }

    @Test
    void leakedWrongValueRegressionIsFixed() {
        // Pre-fix, p["b"] returned "WRONG" with SUCCESS here (upstream commits message #1).
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"p\":{\"k\":\"v\":1},\"b\":\"WRONG\"}");
            OnDemandObject p = doc.atKey("p").getObject();
            p.atKey("k");
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> p.atKey("b").getString()).error());
        }
    }

    // ---- skip_missing_value_error -------------------------------------------------------------

    @Test
    void structuralTokenWhereValueShouldStartIsOutOfPlace() {
        String[] texts = {
                "{\"p\":{\"a\":,\"x\":1},\"b\":\"WRONG\"}",
                "{\"p\":{\"a\"::{\"x\":1}},\"b\":\"WRONG\"}",
                "{\"p\":{\"a\":},\"b\":\"WRONG\"}",
                "{\"p\":{\"a\":[1,,2]},\"b\":\"WRONG\"}",
        };
        for (int t = 0; t < texts.length; t++) {
            final int kind = t;
            for (String key : new String[] {"b", "zz"}) {
                try (OnDemandParser parser = new OnDemandParser()) {
                    OnDemandDocument doc = parser.iterate(texts[kind]);
                    OnDemandObject p = doc.atKey("p").getObject();
                    if (kind == 3) {
                        var arr = p.atKey("a").getArray();
                        var it = arr.iterator();
                        it.next().getInt64();
                    }
                    assertTrue(throwsSomeError(() -> p.atKey(key).getString()),
                            () -> "missing value in " + texts[kind] + " must not be skippable");
                }
            }
        }
        // Colon/comma-as-value shapes report TAPE right away (C++ ASSERT_ERROR TAPE parity).
        for (String text : new String[] {"{\"p\":{\"a\":,\"x\":1},\"b\":\"WRONG\"}",
                                         "{\"p\":{\"a\"::{\"x\":1}},\"b\":\"WRONG\"}",
                                         "{\"p\":{\"a\":},\"b\":\"WRONG\"}"}) {
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(text);
                OnDemandObject p = doc.atKey("p").getObject();
                assertEquals(ErrorCode.TAPE_ERROR,
                        assertThrows(SimdjsonError.class, () -> p.atKey("b").getString()).error(),
                        () -> text);
            }
        }
    }

    // ---- lookup_after_missing_value_error -----------------------------------------------------

    @Test
    void deepLookupAfterMissingValueStaysPoisoned() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc =
                    parser.iterate("{\"o\":{\"p\":{\"c\":,\"x\":1}},\"b\":\"WRONG\"}");
            OnDemandObject o = doc.atKey("o").getObject();
            OnDemandObject p = o.atKey("p").getObject();
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class, () -> p.atKey("zz").getString()).error());
            assertTrue(throwsSomeError(() -> o.atKey("b").getString()));
            assertTrue(throwsSomeError(() -> doc.atKey("b").getString()));
        }
    }

    // ---- skip_after_missing_comma_error -------------------------------------------------------

    @Test
    void valueAfterMissingCommaCannotBeSkipped() {
        String[] texts = {
                "{\"p\":{\"a\":\"x\" 1,\"c\":\"WRONG\"},\"c\":\"right\"}",
                "{\"p\":{\"a\":\"x\" \"y\",\"c\":\"WRONG\"},\"c\":\"right\"}",
                "{\"p\":{\"a\":\"x\" {\"q\":1},\"c\":\"WRONG\"},\"c\":\"right\"}",
                "{\"p\":{\"a\":\"x\" [1],\"c\":\"WRONG\"},\"c\":\"right\"}",
                "{\"p\":{\"a\":\"x\" true},\"c\":\"right\"}",
        };
        for (String text : texts) {
            for (String key : new String[] {"c", "zz"}) {
                try (OnDemandParser parser = new OnDemandParser()) {
                    OnDemandDocument doc = parser.iterate(text);
                    OnDemandObject p = doc.atKey("p").getObject();
                    assertEquals("x", p.atKey("a").getString(), "the good field still reads");
                    assertEquals(ErrorCode.TAPE_ERROR,
                            assertThrows(SimdjsonError.class,
                                    () -> doc.atKey(key).getString()).error(),
                            () -> text + " key=" + key);
                }
            }
        }
    }

    // ---- skip_object_after_comma (positive guard) ----------------------------------------------

    @Test
    void partiallyIteratedObjectKeepsSiblingsReachable() {
        String json = "{\"p\":{\"a\":{\"x\":1,\"y\":[2],\"z\":\"s\"},\"b\":\"right\"},\"b\":\"WRONG\"}";
        for (int stop = 1; stop <= 3; stop++) {
            final int st = stop;
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(json);
                OnDemandObject p = doc.atKey("p").getObject();
                OnDemandObject a = p.atKey("a").getObject();
                int i = 0;
                for (OnDemandField f : a) {
                    f.value().rawJson();
                    if (++i == st) {
                        break;
                    }
                }
                assertEquals("right", p.atKey("b").getString(),
                        () -> "early break at stop=" + st + " must not desynchronize the walk");
            }
        }
    }

    @Test
    void partiallyIteratedNestedContainersKeepParentsReachable() {
        // Same guard for arrays and for a deeper mix than the C++ test covers.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(
                    "{\"p\":{\"a\":[1,[2],{\"m\":3}],\"b\":\"right\"},\"b\":\"WRONG\"}");
            OnDemandObject p = doc.atKey("p").getObject();
            OnDemandArray a = p.atKey("a").getArray();
            int seen = 0;
            for (OnDemandValue v : a) {
                v.rawJson();
                if (++seen == 2) {
                    break;
                }
            }
            assertEquals("right", p.atKey("b").getString());
        }
    }

    // ---- stream after a broken first document (document_stream_tests shape) --------------------

    /**
     * Mirrors {@code stream_stops_after_fatal_error}: the first record
     * ({@code {"a":1,"b" 1}}) parses structurally, its root opens, and the tape error surfaces
     * when the malformed second field is walked; afterwards the batch stops instead of quietly
     * serving the twenty healthy follow-ups (JVM model: fatal walk errors terminate iteration).
     */
    @Test
    void streamStopsAfterFatalErrorInFirstRecord() {
        String base = "{\"a\":1,\"b\" 1}";
        StringBuilder lines = new StringBuilder(base).append('\n');
        StringBuilder seq = new StringBuilder("\u001e").append(base).append('\n');
        StringBuilder commas = new StringBuilder(base).append(',');
        for (int i = 0; i < 20; i++) {
            lines.append("{\"b\":2}\n");
            seq.append("\u001e{\"b\":2}\n");
            commas.append("{\"b\":2},");
        }
        checkStream(lines.toString(), StreamFormat.WHITESPACE_DELIMITED);
        checkStream(seq.toString(), StreamFormat.JSON_SEQUENCE);
        checkStream(commas.toString(), StreamFormat.COMMA_DELIMITED);
    }

    private static void checkStream(String payload, StreamFormat fmt) {
        byte[] b = payload.getBytes(StandardCharsets.UTF_8);
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(b, b.length, fmt);
            java.util.Iterator<OnDemandDocument> it = stream.iterator();
            int docs = 0;
            boolean walkedErr = false;
            boolean stoppedEarly = false;
            try {
                while (it.hasNext()) {
                    OnDemandDocument doc = it.next();
                    docs++;
                    OnDemandObject obj = doc.getObject();
                    if (docs == 1) {
                        try {
                            for (OnDemandField f : obj) {
                                f.unescapedKey();
                            }
                        } catch (SimdjsonError | java.util.NoSuchElementException poisoned) {
                            walkedErr = true;
                        }
                    } else {
                        assertEquals(2L, obj.atKey("b").getInt64());
                    }
                    org.junit.jupiter.api.Assertions.assertTrue(docs <= 21, "unbounded batch");
                }
            } catch (RuntimeException | Error stop) {
                stoppedEarly = true;
            }
            final int seen = docs;
            assertTrue(walkedErr, () -> "broken second field must poison record 1 (fmt=" + fmt + ")");
            assertTrue(stoppedEarly || seen < 21,
                    () -> "a fatal walk error terminates iteration; all 21 records silently served "
                            + "(docs=" + seen + ", fmt=" + fmt + ")");
        }
    }

    // ---- misc issue1661 flips ------------------------------------------------------------------

    @Test
    void issue1661RootGarbageReportsTape() {
        // Updated expectations in ondemand_misc_tests.cpp: {"":],"global-groups":[[]}} now fails
        // with TAPE on both the value and the object lane (previously the garbage was skipped
        // and the field reported ARRAY/INCORRECT_TYPE).
        String docdata = "{\"\":],\"global-groups\":[[]}}";
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(docdata);
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class,
                            () -> doc.atKey("global-groups").type()).error());
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(docdata);
            assertEquals(ErrorCode.TAPE_ERROR,
                    assertThrows(SimdjsonError.class,
                            () -> doc.atKey("global-groups").getObject()).error());
        }
    }

    // ---- helpers -------------------------------------------------------------------------------

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static boolean throwsSomeError(ThrowingRunnable r) {
        try {
            r.run();
            return false;
        } catch (SimdjsonError e) {
            return e.error() != ErrorCode.SUCCESS;
        } catch (Exception e) {
            fail("unexpected non-simdjson failure: " + e);
            return false;
        }
    }
}
