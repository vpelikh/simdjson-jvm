package org.simdjson.ondemand;

import org.simdjson.ErrorCode;

/**
 * A callback invoked once per matched field while walking an object with
 * {@link OnDemandObject#forEach(KeySelector, FieldConsumer)}.
 *
 * <p>This is used by the on-demand deserializer to fill one component per matched field in a
 * single pass over the object. {@link #onField(int, OnDemandValue)} returns an {@link ErrorCode}
 * so that a value-parse error (e.g. a type mismatch) can be propagated straight back out of
 * {@code forEach} instead of being silently dropped.
 */
@FunctionalInterface
public interface FieldConsumer {

    /**
     * Handle one object field whose key matched a {@link KeySelector} key.
     *
     * @param matchedIndex the index of the matched key within the selector
     * @param value the field's value
     * @return {@link ErrorCode#SUCCESS} on success, or an error to abort the walk
     */
    ErrorCode onField(int matchedIndex, OnDemandValue value);
}