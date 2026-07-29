package org.simdjson.ondemand;

import org.simdjson.ErrorCode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A fixed, ordered set of object keys, used to match object fields by index in a single pass.
 *
 * <p>This is the Java runtime analogue of the C++ {@code simdjson::ondemand::key_selector}
 * ({@code generic/ondemand/key_selector.h}). In C++ the selector is built at compile time from a
 * perfect hash over the keys so that matching each field's key costs a constant-time lookup with a
 * single SIMD comparison. Java cannot build a perfect hash at compile time, so this runtime version
 * keeps the same observable contract: it holds an ordered, distinct list of keys, exposes their
 * count and the selector index for any key, and enforces the same key limits (each key non-empty and
 * at most 63 characters, containing no backslash, double-quote or null byte, all distinct).
 *
 * <p>Use a {@code KeySelector} together with {@link OnDemandObject#forEach(KeySelector, FieldConsumer)}
 * to walk an object once and dispatch each matched field to the deserializer's corresponding
 * component — the same "single-pass, indexed" strategy the C++ reflected deserializer uses.
 */
public final class KeySelector {

    /** Maximum number of keys (mirrors the C++ {@code key_selector} limit). */
    public static final int MAX_KEYS = 255;

    /** Maximum length of any single key (mirrors the C++ {@code key_selector} limit). */
    public static final int MAX_KEY_LENGTH = 63;

    private final List<String> keys;
    private final Map<String, Integer> indexByKey;
    /** UTF-8 bytes of each key, in order, for allocation-free raw matching. */
    private final byte[][] rawKeys;
    /** Open-addressing hash table (FNV-1a key-hash -> selector index) for O(1) key matching. */
    private final int[] hashTable;
    private final int tableMask;

    /**
     * Create a {@code KeySelector} from the given keys.
     *
     * @param keys the keys, in order
     * @throws IllegalArgumentException if a key violates the selector limits (empty, longer than
     *         {@link #MAX_KEY_LENGTH}, contains a backslash/double-quote/null byte) or two keys are
     *         equal, or there are more than {@link #MAX_KEYS} keys
     */
    public KeySelector(String... keys) {
        this(keys == null ? List.of() : List.of(keys));
    }

    /**
     * Create a {@code KeySelector} from the given keys.
     *
     * @param keys the keys, in order
     * @throws IllegalArgumentException if a key violates the selector limits or two keys are equal,
     *         or there are more than {@link #MAX_KEYS} keys
     */
    public KeySelector(Iterable<String> keys) {
        if (keys == null) {
            throw new IllegalArgumentException("keys must not be null");
        }
        this.keys = new java.util.ArrayList<>();
        this.indexByKey = new LinkedHashMap<>();
        for (String key : keys) {
            checkKey(key);
            if (indexByKey.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate key in KeySelector: " + key);
            }
            if (indexByKey.size() >= MAX_KEYS) {
                throw new IllegalArgumentException("KeySelector supports at most " + MAX_KEYS + " keys");
            }
            indexByKey.put(key, indexByKey.size());
            this.keys.add(key);
        }
        this.rawKeys = new byte[this.keys.size()][];
        for (int i = 0; i < this.keys.size(); i++) {
            this.rawKeys[i] = this.keys.get(i).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        // Build the open-addressing lookup table (load factor <= 0.5) over FNV-1a key hashes.
        int capacity = 8;
        while (capacity < 2 * this.rawKeys.length) {
            capacity <<= 1;
        }
        if (this.rawKeys.length == 0) {
            capacity = 1;
        }
        this.tableMask = capacity - 1;
        this.hashTable = new int[capacity];
        java.util.Arrays.fill(this.hashTable, -1);
        outer:
        for (int i = 0; i < this.rawKeys.length; i++) {
            int h = fnv1a(this.rawKeys[i]);
            for (int slot = h & this.tableMask;; slot = (slot + 1) & this.tableMask) {
                if (this.hashTable[slot] == -1) {
                    this.hashTable[slot] = i;
                    continue outer;
                }
            }
        }
    }

    /** FNV-1a 32-bit hash of a byte array. */
    private static int fnv1a(byte[] b) {
        int h = 0x811c9dc5;
        for (byte x : b) {
            h = (h ^ (x & 0xff)) * 0x01000193;
        }
        return h;
    }

    private static void checkKey(String key) {
        if (key == null) {
            throw new IllegalArgumentException("Key must not be null");
        }
        if (key.isEmpty()) {
            throw new IllegalArgumentException("Key must not be empty");
        }
        if (key.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "Key longer than " + MAX_KEY_LENGTH + " characters: " + key);
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '\\' || c == '"' || c == '\0') {
                throw new IllegalArgumentException(
                        "Key contains a forbidden character ('\\', '\"', or NUL): " + key);
            }
        }
    }

    /**
     * A selector over the given keys.
     *
     * @param keys the keys, in order
     * @return the selector
     */
    public static KeySelector of(String... keys) {
        return new KeySelector(keys);
    }

    /**
     * The number of keys in this selector.
     *
     * @return the key count
     */
    public int size() {
        return keys.size();
    }

    /**
     * The key at the given selector index.
     *
     * @param index the 0-based index
     * @return the key
     */
    public String key(int index) {
        return keys.get(index);
    }

    /**
     * An immutable view of all keys, in order.
     *
     * @return an unmodifiable list of the keys
     */
    public List<String> keys() {
        return java.util.Collections.unmodifiableList(keys);
    }

    /**
     * Whether this selector contains the given key.
     *
     * @param key the key to look up
     * @return {@code true} if present
     */
    public boolean contains(String key) {
        return indexByKey.containsKey(key);
    }

    /**
     * The selector index for the given key.
     *
     * @param key the key to look up
     * @return an {@link Optional} holding the index if the key is in this selector, otherwise
     *         empty
     */
    public Optional<Integer> matchIndex(String key) {
        return Optional.ofNullable(indexByKey.get(key));
    }

    /**
     * Match a raw (possibly escaped) JSON key against this selector without allocating a decoded
     * {@link String}. Selector keys always contain no escapes, so an unescaped raw key matches its
     * encoded bytes directly. If the raw key contains a backslash escape, {@link #KEY_ESCAPED} is
     * returned (the caller unescapes and matches by decoded name). Otherwise returns the selector
     * index or {@link #KEY_MISS} if the key is absent.
     *
     * @param rawKey the raw JSON key (just after the opening quote)
     * @return the selector index, {@link #KEY_MISS} if absent, or {@link #KEY_ESCAPED} if the key
     *         contains an escape
     */
    int matchRawKey(RawJsonString rawKey) {
        // One pass: compute the FNV-1a hash and detect any escape in a single scan of the raw key.
        int h = 0x811c9dc5;
        for (int i = 0;; i++) {
            byte c = rawKey.charAt(i);
            if (c == '"') {
                break;
            }
            if (c == '\\') {
                return KEY_ESCAPED;
            }
            h = (h ^ (c & 0xff)) * 0x01000193;
        }
        // Probe the open-addressing table; confirm each candidate with a byte-compare so that
        // distinct keys sharing a hash slot cannot falsely match.
        int slot = h & tableMask;
        for (int probes = 0; probes < hashTable.length; probes++, slot = (slot + 1) & tableMask) {
            int candidate = hashTable[slot];
            if (candidate < 0) {
                return KEY_MISS; // empty slot: key not present
            }
            if (rawKey.unsafeIsEqual(rawKeys[candidate])) {
                return candidate;
            }
        }
        return KEY_MISS;
    }

    /** Sentinel returned by {@link #matchRawKey} when the key is not in this selector. */
    static final int KEY_MISS = -1;

    /** Sentinel returned by {@link #matchRawKey} when the key contains a backslash escape. */
    static final int KEY_ESCAPED = -2;

    /**
     * All keys in this selector.
     *
     * @return an immutable set of the keys
     */
    public Set<String> keySet() {
        return java.util.Collections.unmodifiableSet(indexByKey.keySet());
    }

    @Override
    public String toString() {
        return "KeySelector" + keys;
    }
}