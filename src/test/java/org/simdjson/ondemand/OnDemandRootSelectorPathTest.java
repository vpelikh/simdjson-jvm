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
}
