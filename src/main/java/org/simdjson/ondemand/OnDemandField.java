package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

/**
 * A JSON field (key/value pair) in an object, returned from object iteration.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::field}
 * ({@code generic/ondemand/field.h}, {@code field-inl.h}).
 */
public record OnDemandField(RawJsonString key, OnDemandValue value) {

    /**
     * Create a JSON field.
     *
     * @param key the field's key as a {@link RawJsonString}, or {@code null} for an invalid field
     * @param value the field's value, or {@code null} for an invalid field
     */
    public OnDemandField {
    }

    /**
     * Create a new invalid field.
     *
     * @return an invalid field, with {@link #key()} and {@link #value()} both {@code null}
     */
    public static OnDemandField invalid() {
        return new OnDemandField(null, null);
    }

    static OnDemandField start(ValueIterator parentIter) {
        RawJsonString keyResult = parentIter.fieldKey();
        ErrorCode e = parentIter.fieldValue();
        if (e != ErrorCode.SUCCESS) {
            throw new SimdjsonError(e);
        }
        return new OnDemandField(keyResult, new OnDemandValue(parentIter.child()));
    }

    /**
     * The field's key as a {@code byte[]} (the raw JSON bytes just after the opening quote,
     * up to but excluding the closing quote). Does not unescape and includes no quotes.
     */
    public byte[] rawKeyBytes() {
        // Find the closing quote.
        int len = 0;
        while (key.charAt(len) != '"') {
            len++;
        }
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = key.charAt(i);
        }
        return out;
    }

    /**
     * The field's key as a {@link String}, unescaped from the string buffer. Consumes the key.
     */
    public String unescapedKey(boolean allowReplacement) {
        if (key == null) {
            throw new SimdjsonError(ErrorCode.UNINITIALIZED);
        }
        String answer =
                value.iter().jsonIter().parser().unescape(key, value.iter().jsonIter(), allowReplacement);
        key.consume();
        return answer;
    }

    /**
     * The field's key as a {@link String}, unescaped.
     */
    public String unescapedKey() {
        return unescapedKey(false);
    }

    @Override
    public String toString() {
        if (key == null) {
            return "null:null";
        }
        return key + ":" + value.rawJsonToken().trim();
    }
}