package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins how the C++ root-selector rule lands on the value seam here: {@code "$"} is the
 * JSONPath root selector, so {@link OnDemandValue#atPath(String)} must return the receiver
 * itself — the same thing {@code value::at_pointer("")} already does — while objects and
 * arrays keep rejecting both spellings, as this backend's persistent container-side guard
 * has always required for {@code at_pointer("")}.
 */
class OnDemandRootSelectorPathTest {

    private static final String JSON =
            "{\"n\":42,\"s\":\"x\",\"t\":true,\"arr\":[5],\"obj\":{\"k\":1}}";

    @Test
    void valueAtPathDollarReturnsTheReceiverItself() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(JSON);
            assertEquals(42L, doc.atKey("n").atPath("$").getInt64(), "number value roots to itself");
            assertEquals("x", doc.atKey("s").atPath("$").getString(), "string value roots to itself");
            assertTrue(doc.atKey("t").atPath("$").getBool(), "bool value roots to itself");
            // Receiver semantics survive descending afterwards through the same handle.
            assertEquals(5L, doc.atKey("arr").atPath("$").getArray().at(0L).getInt64());
            assertEquals(1L, doc.atKey("obj").atPath("$").getObject().atKey("k").getInt64());
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[{\"z\":7}]");
            OnDemandValue first = doc.getArray().at(0L);
            assertEquals(7L, first.atPath("$").atPath("$.z").getInt64(),
                    "an element receiver can continue with real paths");
        }
    }

    @Test
    void valuesStillRejectOtherBadPaths() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(JSON);
            // Only "$" short-circuits; an empty path and non-selector garbage stay invalid.
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> doc.atKey("n").atPath("")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> doc.atKey("n").atPath("nope[")).error());
        }
    }

    @Test
    void containersKeepRejectingTheRootSelectorAndEmptyPointer() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(JSON);
            OnDemandObject obj = doc.getObject();
            OnDemandArray arr = doc.atKey("arr").getArray();
            // Upstream notes that On-Demand object and array keep rejecting $, as their
            // at_pointer("") does — here the rejection also covers the selector spelling.
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> obj.atPath("$")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> arr.atPath("$")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> obj.atPointer("")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> arr.atPointer("")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> obj.atPath("")).error());
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> arr.atPath("")).error());
        }
    }

    @Test
    void documentRootAcceptsTheRootSelector() {
        // Mirrors the C++ document-level rows: run_success_test({"answer":42}, "$"),
        // run_success_test([1,2], "$") and run_failure_test(42, "$", SCALAR_DOCUMENT_AS_VALUE).
        // The empty path already answered with the whole document; "$" must do the same, and a
        // scalar document keeps inheriting the "not a value" verdict from getValue().
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(42L, parser.iterate("{\"answer\":42}").atPath("$").atKey("answer").getInt64(),
                    "an object document answers the root selector");

            OnDemandValue list = parser.iterate("[1,2]").atPath("$");
            assertEquals(2L, list.getArray().countElements(), "the root value renders the whole array");
            assertEquals(2L, parser.iterate("[1,2]").atPath("$").getArray().at(1L).getInt64(),
                    "queries continue from the root value");

            OnDemandDocument scalarDoc = parser.iterate("42");
            assertEquals(ErrorCode.SCALAR_DOCUMENT_AS_VALUE,
                    assertThrows(SimdjsonError.class, () -> scalarDoc.atPath("$")).error(),
                    "a scalar document is still not a value");

            // The two spellings agree, as they do in C++ where both short-circuit together.
            OnDemandDocument doc = parser.iterate("{\"answer\":42}");
            assertEquals(42L, doc.atPath("").atKey("answer").getInt64());
        }
    }

    @Test
    void rootSelectorChainLegsMirrorUpstreamCases() {
        // Mirrors ondemand json_path_tests.root_selector_on_value:
        // doc.at_path("$.a") → value.at_path("$") renders the same subtree, chained queries keep
        // resolving, scalars answer "$" with themselves, and non-selector garbage on a scalar
        // stays INVALID_JSON_POINTER.
        String json = "{\"a\":{\"b\":[1,2]},\"n\":7}";
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(json);
            OnDemandValue val = doc.atPath("$.a");
            OnDemandValue self = val.atPath("$");
            assertEquals("{\"b\":[1,2]}",
                    self.toJsonString().replaceAll("\\s+", ""),
                    "the receiver renders its own subtree");
            assertEquals(2L, doc.atPath("$.a").atPath("$").atPath("$.b[1]").getInt64(),
                    "chained selectors resolve through the receiver");
            assertEquals(7L, doc.atPath("$.n").atPath("$").getInt64(),
                    "a scalar answers $ with itself");
            OnDemandValue scalar = doc.atPath("$.n");
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> scalar.atPath("$.x")).error(),
                    "non-selector garbage on a scalar stays invalid");
        }
    }
}
