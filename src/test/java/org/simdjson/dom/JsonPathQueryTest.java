package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the basic JSONPath query helper (issue #13).
 *
 * <p>Covers the {@code $.store.book[0].title} style plus the specific regression: an
 * unterminated bracket-quoted key inside a wildcard walk must error eagerly rather than
 * silently returning an empty result.
 */
class JsonPathQueryTest {

    private static final String STORE = """
            {
              "store": {
                "book": [
                  { "category": "reference", "author": "Nigel Rees", "title": "Sayings of the Century", "price": 8.95 },
                  { "category": "fiction", "author": "Evelyn Waugh", "title": "Sword of Honour", "price": 12.99 }
                ],
                "bicycle": { "color": "red", "price": 19.95 }
              },
              "expensive": 10
            }
            """;

    private final DomParser parser = new DomParser();

    @org.junit.jupiter.api.AfterEach
    void closeParser() {
        parser.close();
    }

    private DomElement parse(String json) {
        return parser.parse(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String stringOf(DomElement e) {
        return e.getString();
    }

    @Test
    void basicMemberAndIndexPath() {
        List<DomElement> titles = JsonPathQuery.query(parse(STORE), "$.store.book[0].title");
        assertEquals(1, titles.size());
        assertEquals("Sayings of the Century", stringOf(titles.get(0)));

        assertEquals("Sword of Honour", stringOf(JsonPathQuery.query(parse(STORE), "$.store.book[1].title").get(0)));
        assertEquals("red", stringOf(JsonPathQuery.query(parse(STORE), "$.store.bicycle.color").get(0)));
        assertEquals(10L, JsonPathQuery.query(parse(STORE), "$.expensive").get(0).getInt64());
    }

    @Test
    void rootSelectorNamesTheRoot() {
        // Upstream recognizes the lone '$' as the JSONPath root selector (it used to
        // convert to an empty pointer and be rejected as INVALID_JSON_POINTER): it names
        // the element the query is applied to, over any document type.
        assertTrue(JsonPathQuery.isValid("$"));
        List<DomElement> roots = JsonPathQuery.query(parse(STORE), "$");
        assertEquals(1, roots.size());
        assertEquals(10L, roots.get(0).atPath("$.expensive").getInt64());
        assertEquals(42L, JsonPathQuery.query(parse("{\"answer\":42}"), "$").get(0)
                .atPath("$.answer").getInt64());
        assertEquals(2L, JsonPathQuery.query(parse("[1,2]"), "$").get(0).getArray().at(1).getInt64());
        // Scalars answer $ too, as at_path_with_wildcard("$") does.
        assertEquals(42L, JsonPathQuery.query(parse("42"), "$").get(0).getInt64());
        assertTrue(JsonPathQuery.query(parse("null"), "$").get(0).isNull());
    }

    @Test
    void quotedBracketKey() {
        String json = "{\"a b\": {\"c d\": 7}}";
        List<DomElement> r = JsonPathQuery.query(parse(json), "$['a b'][\"c d\"]");
        assertEquals(1, r.size());
        assertEquals(7L, r.get(0).getInt64());
        // A plain single-quoted key also resolves.
        assertEquals("red", stringOf(JsonPathQuery.query(parse(STORE), "$['store']['bicycle']['color']").get(0)));
    }

    @Test
    void arrayWildcard() {
        List<DomElement> all = JsonPathQuery.query(parse(STORE), "$.store.book[*].title");
        assertEquals(2, all.size());
        assertEquals("Sayings of the Century", stringOf(all.get(0)));
        assertEquals("Sword of Honour", stringOf(all.get(1)));
    }

    @Test
    void objectWildcardValues() {
        String json = "{\"a\": 1, \"b\": 2, \"c\": 3}";
        List<DomElement> values = JsonPathQuery.query(parse(json), "$.*");
        assertEquals(3, values.size());
    }

    @Test
    void nestedWildcard() {
        String json = "{\"groups\": [[{\"v\":1},{\"v\":2}],[{\"v\":3}]]}";
        List<DomElement> vs = JsonPathQuery.query(parse(json), "$.groups[*][*].v");
        assertEquals(3, vs.size());
    }

    // ------------------------------------------------------------------
    // Regression: malformed bracket-quoted keys must fail eagerly
    // ------------------------------------------------------------------

    @Test
    void unterminatedBracketQuotedKeyInsideWildcardErrorsEagerly() {
        // The wildcard walk would visit zero children for an empty object, so a lazy
        // implementation would silently succeed. Validation must make it throw.
        assertFalse(JsonPathQuery.isValid("$.*['key"));
        assertThrows(SimdjsonError.class, () -> JsonPathQuery.query(parse("{}"), "$.*['key"));
        assertThrows(SimdjsonError.class, () -> JsonPathQuery.query(parse("{\"store\":{}}"), "$.store.book[*]['title"));
        assertThrows(SimdjsonError.class, () -> JsonPathQuery.query(parse("{}"), "$['unterminated"));
        assertThrows(SimdjsonError.class, () -> JsonPathQuery.query(parse("[]"), "$[*]['x"));
    }

    @Test
    void unterminatedBracketQuotedKeyReportsInvalidJsonPointer() {
        SimdjsonError e = assertThrows(SimdjsonError.class,
                () -> JsonPathQuery.query(parse("{}"), "$.*['key"));
        assertEquals(ErrorCode.INVALID_JSON_POINTER, e.error());
    }

    @Test
    void malformedPathsRejected() {
        assertFalse(JsonPathQuery.isValid(""));
        assertFalse(JsonPathQuery.isValid("store.book"));
        assertFalse(JsonPathQuery.isValid("$.store."));
        assertFalse(JsonPathQuery.isValid("$.store["));
        assertFalse(JsonPathQuery.isValid("$.store[]"));
        assertFalse(JsonPathQuery.isValid("$.store['a']x"));
    }

    @Test
    void wellFormedPathsAccepted() {
        assertTrue(JsonPathQuery.isValid("$.store.book[0].title"));
        assertTrue(JsonPathQuery.isValid("$.*"));
        assertTrue(JsonPathQuery.isValid("$[*]"));
        assertTrue(JsonPathQuery.isValid("$['a b']"));
        assertTrue(JsonPathQuery.isValid("$[0]"));
        assertTrue(JsonPathQuery.isValid("$.store.book[*].title"));
    }
}