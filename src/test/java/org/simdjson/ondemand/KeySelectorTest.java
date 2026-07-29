package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeySelectorTest {

    @Test
    void exposesKeysInOrder() {
        KeySelector sel = KeySelector.of("a", "b", "c");
        assertEquals(3, sel.size());
        assertEquals(List.of("a", "b", "c"), sel.keys());
        assertEquals("a", sel.key(0));
        assertEquals("c", sel.key(2));
        assertTrue(sel.contains("b"));
        assertFalse(sel.contains("zzz"));
    }

    @Test
    void matchesIndexByKey() {
        KeySelector sel = KeySelector.of("make", "model", "year");
        assertTrue(sel.matchIndex("year").isPresent());
        assertEquals(2, sel.matchIndex("year").get());
        assertEquals(0, sel.matchIndex("make").get());
        assertFalse(sel.matchIndex("unknown").isPresent());
    }

    @Test
    void rejectsDuplicateKeys() {
        assertThrows(IllegalArgumentException.class, () -> KeySelector.of("x", "x"));
    }

    @Test
    void rejectsInvalidKeys() {
        assertThrows(IllegalArgumentException.class, () -> KeySelector.of(""));
        assertThrows(IllegalArgumentException.class, () -> KeySelector.of("a\"b"));
        assertThrows(IllegalArgumentException.class, () -> KeySelector.of("a\\b"));
        assertThrows(IllegalArgumentException.class, () -> KeySelector.of("a\0b"));
    }

    @Test
    void rejectsOverlongKey() {
        String longKey = "k".repeat(KeySelector.MAX_KEY_LENGTH + 1);
        assertThrows(IllegalArgumentException.class, () -> KeySelector.of(longKey));
    }

    @Test
    void supportsMaxKeys() {
        String[] keys = new String[KeySelector.MAX_KEYS];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = "k" + i;
        }
        KeySelector sel = KeySelector.of(keys);
        assertEquals(KeySelector.MAX_KEYS, sel.size());
    }

    // ------------------------------------------------------------------ raw key matching (hash table)

    /** Wrap a raw JSON key (just the material, no quotes) as a RawJsonString followed by a quote. */
    private static RawJsonString rawKey(String s) {
        byte[] bytes = new byte[64];
        byte[] content = (s + '"').getBytes(java.nio.charset.StandardCharsets.UTF_8);
        System.arraycopy(content, 0, bytes, 0, Math.min(content.length, bytes.length));
        return new RawJsonString(java.lang.foreign.MemorySegment.ofArray(bytes), 0);
    }

    @Test
    void matchRawKeyFindsByIndexAcrossManyKeys() {
        String[] keys = new String[80];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = "field_" + i;
        }
        KeySelector sel = KeySelector.of(keys);
        assertEquals(keys.length, sel.size());
        for (int i = 0; i < keys.length; i++) {
            assertEquals(i, sel.matchRawKey(rawKey(keys[i])), "raw key " + keys[i]);
        }
    }

    @Test
    void matchRawKeyReturnsMissForAbsentKey() {
        KeySelector sel = KeySelector.of("a", "b", "c");
        assertEquals(KeySelector.KEY_MISS, sel.matchRawKey(rawKey("zzz")));
        assertEquals(KeySelector.KEY_MISS, sel.matchRawKey(rawKey("")));
    }

    @Test
    void matchRawKeyDistinguishesKeysSharingHashPrefix() {
        // Keys sharing a leading prefix still map to the correct (distinct) selector index.
        KeySelector sel = KeySelector.of("a", "aa", "aaa", "aaaa", "aaaaa", "aaaaaa", "aaaaaaa", "aaaaaaaa");
        for (int i = 0; i < 8; i++) {
            String k = "a".repeat(i + 1);
            assertEquals(i, sel.matchRawKey(rawKey(k)), "key " + k);
        }
        assertEquals(KeySelector.KEY_MISS, sel.matchRawKey(rawKey("a".repeat(9))));
    }

    @Test
    void matchRawKeySignalsEscapedKey() {
        KeySelector sel = KeySelector.of("aAb");
        // "a\u0041b" is escaped in JSON.
        assertEquals(KeySelector.KEY_ESCAPED, sel.matchRawKey(rawKey("a\\u0041b")));
    }

    @Test
    void matchRawKeyCorrectUnderCollisionPressure() {
        Random rnd = new Random(1);
        // A max-size selector over a tiny alphabet forces many FNV hash / table collisions.
        String[] keys = new String[KeySelector.MAX_KEYS];
        Set<String> used = new HashSet<>();
        for (int i = 0; i < keys.length; i++) {
            String k;
            do {
                k = alpha(rnd, 'a', 'c', 3 + rnd.nextInt(10));
            } while (!used.add(k));
            keys[i] = k;
        }
        KeySelector sel = KeySelector.of(keys);
        for (String k : used) {
            int m = sel.matchRawKey(rawKey(k));
            assertTrue(m >= 0, "present key should match: " + k);
            assertEquals(k, sel.keys().get(m), "correct index for " + k);
        }
        for (int i = 0; i < 2000; i++) {
            String absent = alpha(rnd, 'a', 'c', 3 + rnd.nextInt(10));
            if (used.contains(absent)) {
                continue;
            }
            assertEquals(KeySelector.KEY_MISS, sel.matchRawKey(rawKey(absent)), "absent key: " + absent);
        }
    }

    private static String alpha(Random r, char lo, char hi, int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append((char) (lo + r.nextInt(hi - lo + 1)));
        }
        return sb.toString();
    }
}