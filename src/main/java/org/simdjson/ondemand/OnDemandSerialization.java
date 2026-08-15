package org.simdjson.ondemand;


/**
 * Raw, lazy on-demand serialization, corresponding to upstream {@code to_json_string}.
 * These operations consume the value and preserve its original JSON spelling rather than
 * minifying or reformatting it. They do not build a DOM or fully validate skipped JSON.
 */
public final class OnDemandSerialization {
    private OnDemandSerialization() {}

    /** Serialize and consume a value. */
    public static String toJsonString(OnDemandValue value) {
        return value.toJsonString();
    }

    /** Serialize and consume a document, including scalar documents. */
    public static String toJsonString(OnDemandDocument document) {
        return document.toJsonString();
    }

    /** Serialize an entire array and consume any remaining elements. */
    public static String toJsonString(OnDemandArray array) {
        return array.toJsonString();
    }

    /** Serialize an entire object and consume any remaining fields. */
    public static String toJsonString(OnDemandObject object) {
        return object.toJsonString();
    }

    /** Serialize and consume a value (alias for {@link #toJsonString(OnDemandValue)}). */
    public static String serialize(OnDemandValue value) {
        return value.toJsonString();
    }

    /** Serialize and consume a document (alias for {@link #toJsonString(OnDemandDocument)}). */
    public static String serialize(OnDemandDocument document) {
        return document.toJsonString();
    }

    /** Serialize an array (alias for {@link #toJsonString(OnDemandArray)}). */
    public static String serialize(OnDemandArray array) {
        return array.toJsonString();
    }

    /** Serialize an object (alias for {@link #toJsonString(OnDemandObject)}). */
    public static String serialize(OnDemandObject object) {
        return object.toJsonString();
    }
}
