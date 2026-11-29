package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins that at_path unquotes bracket keys on the on-demand side: mirrors
 * {@code json_path_tests.quoted_key_in_at_path} from ondemand_json_path_tests.cpp — and
 * the extra legs its DOM sibling added — against every at_path seam of this backend. The
 * converter fix landed together with the DOM-side cases; these assert the on-demand
 * behaviour so it cannot regress: {@code $['a']} addresses the key a, quotes included only when
 * the key itself carries them, malformed quoting stays INVALID_JSON_POINTER, and unquoted
 * bracket keys keep working exactly as written.
 */
class OnDemandBracketKeyPathTest {

    private static final String JSON = "{\"a\":{\"b\":1,\"c/d\":2,\"e~f\":3},\"'a'\":{\"'b'\":9}}";

    @Test
    void bracketQuotedKeysResolveThroughDocumentAtPath() {
        String[] one = {"$['a']['b']", "$[\"a\"][\"b\"]", "$.a['b']", "$['a'].b"};
        try (OnDemandParser parser = new OnDemandParser()) {
            for (String path : one) {
                OnDemandDocument doc = parser.iterate(JSON);
                assertEquals(1L, doc.atPath(path).getInt64(), path);
            }
            OnDemandDocument doc = parser.iterate(JSON);
            assertEquals(2L, doc.atPath("$['a']['c/d']").getInt64());
            assertEquals(3L, doc.atPath("$['a']['e~f']").getInt64());
            // The path still finds an object node, not just scalars.
            assertEquals(JsonType.OBJECT, doc.atPath("$['a']").type());
            // Quotes are not part of the key: reaching a quoted key requires quoting it.
            assertEquals(9L, doc.atPath("$[\"'a'\"][\"'b'\"]").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD,
                    assertThrows(SimdjsonError.class, () -> doc.atPath("$['a']['x']")).error());
        }
    }

    @Test
    void malformedBracketQuotingIsRejected() {
        // A quoted key needs its closing quote and the ']' right after it.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(JSON);
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> doc.atPath("$['a']['b")).error());
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(JSON);
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> doc.atPath("$['a'")).error());
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(JSON);
            assertEquals(ErrorCode.INVALID_JSON_POINTER,
                    assertThrows(SimdjsonError.class, () -> doc.atPath("$['a'x]")).error());
        }
    }

    @Test
    void unquotedBracketKeysStayVerbatim() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(JSON);
            assertEquals(1L, doc.atPath("$[a][b]").getInt64(), "an unquoted bracket key is the key as written");
        }
        // Same on the numeric-index leg: [0]-style pointers stay untouched.
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("{\"l\":[{\"m\":7}]}");
            assertEquals(7L, doc.atPath("$.l[0]['m']").getInt64());
        }
    }

    @Test
    void bracketKeysResolveFromObjectsAndArraysToo() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(JSON);
            OnDemandObject a = doc.atKey("a").getObject();
            assertEquals(1L, a.atPath("$['b']").getInt64(), "object seam");
            assertEquals(3L, a.atPath("$.e~f").getInt64(), "tilde key through dot form");
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate("[{\"z\":4}]");
            OnDemandValue first = doc.getArray().at(0L);
            assertEquals(4L, first.atPath("$['z']").getInt64(), "array element seam");
        }
    }
}
