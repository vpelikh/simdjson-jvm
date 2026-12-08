package org.simdjson.dom;

import org.simdjson.internal.TapeRef;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * A key/value pair in a JSON object.
 *
 * <p>Port of the C++ {@code simdjson::dom::key_value_pair}
 * ({@code include/simdjson/dom/object.h}): a field's unescaped key ({@link #key()}) and its value
 * ({@link #value()}).
 *
 * <h2>The key is decoded on demand</h2>
 *
 * <p>Pairs produced by {@link DomObject} iteration carry the tape slot of the key rather than the
 * decoded {@link String}: {@link #key()} unescapes it on first use and caches the result. A walk
 * that reads values only — the shape of most aggregation workloads — therefore decodes no keys at
 * all, while {@code field.key()} still returns exactly the same unescaped string as before. This
 * matters because decoding a key costs a {@code byte[]} copy out of the parser's string buffer plus
 * a UTF-8 decode: eagerly paying it per member made navigation allocate more than Jackson's whole
 * tree build (2.10 MB vs 1.56 MB per twitter.json parse, with {@code TapeRef.getString} alone at
 * 22% of CPU in that workload), which defeats the point of a lazily-materialised DOM.
 *
 * <h2>Matching a key without decoding it</h2>
 *
 * <p>{@link #keyLength()} and {@link #keyEqualsBytes(byte[])} read the unescaped bytes straight off
 * the parser's string buffer, so a filtering walk can compare keys with no allocation at all. They
 * are the port of C++ {@code key_value_pair::size()}/{@code key_equals(std::string_view)}, which is
 * zero-copy because {@code std::string_view} points into the tape; on the JVM an escaping-free
 * {@link String} cannot alias parser memory, so the explicit comparators stand in for that view.
 * {@link DomObject#atKey(String)} already uses this path for lookups.
 *
 * <p><strong>Lifetime.</strong> Like every other DOM view, a pair produced by iteration borrows
 * parser-owned memory: {@link #key()} reads the tape whenever it has not been cached yet, so
 * decoding after the owning {@link org.simdjson.dom.DomParser} has parsed another document observes
 * the new tape. That is the same "valid until the next parse" rule as every other accessor on a
 * borrowed element, just moved from the whole subtree to the key.
 *
 * <p><strong>Not thread safe.</strong> The cached key is a plain field; concurrent {@link #key()}
 * calls on one pair may decode twice (a benign race, never a corrupted string), consistent with the
 * parser-not-thread-safe contract of the DOM API.
 */
public final class KeyValuePair {

    /** Tape owner for a pair produced by iteration; {@code null} for a detached literal-key pair. */
    private final Document doc;

    /** Tape slot holding the key. Only meaningful when {@link #doc} is non-null. */
    private final long keyIndex;

    /** The field value. */
    private final DomElement value;

    /**
     * The decoded key: supplied up front by {@link #KeyValuePair(String, DomElement)}, otherwise
     * materialised from the tape on the first {@link #key()} call and reused afterwards.
     */
    private String key;

    /**
     * A pair borrowing the key's tape slot; {@link #key()} decodes it on demand.
     *
     * @param doc      the document owning the tape
     * @param keyIndex the tape slot of the (string) key entry
     * @param value    the field value
     */
    KeyValuePair(Document doc, long keyIndex, DomElement value) {
        this.doc = Objects.requireNonNull(doc, "doc");
        this.keyIndex = keyIndex;
        this.value = Objects.requireNonNull(value, "value");
    }

    /**
     * Create a key/value pair from an already decoded key.
     *
     * <p>Pairs built this way are detached from any tape: {@link #key()} returns the supplied
     * string and {@link #keyLength()}/{@link #keyEqualsBytes(byte[])} fall back to re-encoding it.
     * Iteration hands back tape-backed pairs instead, which is what makes key decoding lazy.
     *
     * @param key   the unescaped field key
     * @param value the field value
     */
    public KeyValuePair(String key, DomElement value) {
        this.doc = null;
        this.keyIndex = -1;
        this.value = Objects.requireNonNull(value, "value");
        this.key = Objects.requireNonNull(key, "key");
    }

    /**
     * The unescaped field key.
     *
     * <p>For a pair produced by {@link DomObject} iteration this decodes the key from the tape on
     * first call and caches the result, so callers that never touch the key pay nothing. Prefer
     * {@link #keyEqualsBytes(byte[])} when the key is only being compared.
     *
     * @return the unescaped field key
     */
    public String key() {
        String k = key;
        if (k == null) {
            k = new TapeRef(doc, keyIndex).getString();
            key = k;
        }
        return k;
    }

    /**
     * The field value.
     *
     * @return the value bound to this key
     */
    public DomElement value() {
        return value;
    }

    /**
     * The byte length of the unescaped key, read from the tape without decoding it.
     *
     * <p>Counterpart of C++ {@code key_value_pair::size()} over {@code std::string_view}. A detached
     * pair (see {@link #KeyValuePair(String, DomElement)}) answers with the UTF-8 length of its
     * stored key instead.
     *
     * @return the number of UTF-8 bytes in the unescaped key
     */
    public int keyLength() {
        if (doc == null) {
            return key.getBytes(StandardCharsets.UTF_8).length;
        }
        return new TapeRef(doc, keyIndex).getStringLength();
    }

    /**
     * Whether this field's unescaped key equals {@code utf8}, comparing the raw bytes held on the
     * parser's string buffer (no {@code byte[]}, no {@code String}, no UTF-8 decode).
     *
     * <p>Port of C++ {@code key_value_pair::key_equals(std::string_view)}: length-mismatch rejects
     * first, then a vectorised compare of the payload bytes. {@link DomObject#atKey(String)} uses
     * the same mechanism for lookups; this method exposes it for filtering walks.
     *
     * @param utf8 the probe key, already UTF-8 encoded by the caller
     * @return {@code true} if this key equals {@code utf8}
     */
    public boolean keyEqualsBytes(byte[] utf8) {
        Objects.requireNonNull(utf8, "utf8");
        if (doc == null) {
            return key.equals(new String(utf8, StandardCharsets.UTF_8));
        }
        return new TapeRef(doc, keyIndex).keyEquals(utf8);
    }

    /**
     * Whether {@code o} is a pair with the same key and the same value.
     *
     * <p>Component-wise, matching the record-shaped surface this class replaced: the key comparison
     * goes through {@link #key()}, so a tape-backed pair and a detached pair carrying the same key
     * string are interchangeable.
     */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof KeyValuePair other && value.equals(other.value) && key().equals(other.key());
    }

    @Override
    public int hashCode() {
        int h = value.hashCode();
        return 31 * (31 + key().hashCode()) + h;
    }

    /** Record-style rendering, e.g. {@code KeyValuePair[key=id, value=...]}. */
    @Override
    public String toString() {
        return "KeyValuePair[key=" + key() + ", value=" + value + "]";
    }
}
