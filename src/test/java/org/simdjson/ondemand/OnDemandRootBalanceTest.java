package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.PaddedStringView;
import org.simdjson.SimdjsonError;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins that no comma is read past an unbalanced root container: this mirrors
 * {@code error_tests.unbalanced_root_followed_by_comma} from
 * tests/ondemand/ondemand_error_tests.cpp — every document whose padding starts with '}', ']'
 * or ',' runs the balance scan instead of letting an unclosed inner container read the extra
 * byte as its closer or a separator.
 */
class OnDemandRootBalanceTest {

    /** Like the C++ lambda: content of {@code json}, then {@code after}, then blank padding. */
    private static PaddedStringView paddedTail(String json, char after) {
        byte[] s = json.getBytes(StandardCharsets.UTF_8);
        int cap = s.length + 1 + 64;
        byte[] buf = new byte[cap];
        System.arraycopy(s, 0, buf, 0, s.length);
        buf[s.length] = (byte) after;
        java.util.Arrays.fill(buf, s.length + 1, cap, (byte) ' ');
        return new PaddedStringView(MemorySegment.ofArray(buf), s.length, cap);
    }

    @Test
    void unbalancedRootFollowedByCommaOrBracketIsRejected() {
        String[] docs = {"[[]", "[[[]]", "{\"a\":[{}"};
        String[] pointers = {"/1", "/1", "/a/1"};
        for (int d = 0; d < docs.length; d++) {
            final int k = d;
            for (char after : new char[]{',', ']', '}'}) {
                try (OnDemandParser parser = new OnDemandParser()) {
                    OnDemandDocument doc = parser.iterate(paddedTail(docs[k], after));
                    String desc = docs[k] + " followed by '" + after + "'";
                    // Upstream only requires “some error” out of at_pointer(...).type(); the
                    // balance scan reports the incomplete document up front here.
                    if (docs[k].startsWith("[")) {
                        assertEquals(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT,
                                assertThrows(SimdjsonError.class, doc::getArray, desc).error());
                    } else {
                        assertEquals(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT,
                                assertThrows(SimdjsonError.class, doc::getObject, desc).error());
                    }
                    assertTrueLookupFails(parser, docs[k], after, pointers[k]);
                }
            }
        }
    }

    /** Fresh document, lookup path only: at_pointer must also refuse to serve the garbage. */
    private static void assertTrueLookupFails(OnDemandParser used, String json, char after,
                                              String pointer) {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(paddedTail(json, after));
            String desc = json + " followed by '" + after + "' via " + pointer;
            assertThrows(SimdjsonError.class, () -> doc.atPointer(pointer).type(), desc);
        }
    }

    @Test
    void balancedRootFollowedByCommaStaysUsable() {
        // The positive leg of the upstream test: "[1,2]," is fine and the second element reads.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(paddedTail("[1,2]", ','));
            assertEquals(2L, doc.atPointer("/1").getInt64());
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(paddedTail("{\"a\":[1]}", ','));
            assertEquals(1L, doc.atPointer("/a/0").getInt64());
        }
    }
}
