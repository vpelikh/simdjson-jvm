package org.simdjson.ondemand;

import org.simdjson.SimdjsonError;

/**
 * A strategy that converts an on-demand JSON {@link OnDemandValue} into a Java object of type
 * {@code T}.
 *
 * <p>This is the Java analogue of the C++ {@code simdjson::ondemand::deserialize} customization
 * point ({@code generic/ondemand/deserialize.h}). Whereas C++ uses {@code tag_invoke(deserialize_tag,
 * val, out)} to fill a caller-provided destination, Java objects (especially records) are usually
 * immutable, so a Java {@code Deserializer} <em>returns</em> a freshly constructed instance instead
 * of mutating one. Errors are reported by throwing a {@link SimdjsonError} (the same error-code model
 * the rest of the on-demand API uses), never returned.
 *
 * <p>Because a {@code Deserializer} is a {@link FunctionalInterface}, you can define custom
 * deserializers inline as lambdas, or compose the ready-made ones from {@link StdDeserializer}:
 *
 * <pre>{@code
 * Deserializer<Point> point = val -> {
 *     OnDemandObject obj = val.getObject();
 *     return new Point(
 *         obj.atKey("x").getInt32(),
 *         obj.atKey("y").getInt32()
 *     );
 * };
 * }</pre>
 *
 * @param <T> the type this deserializer produces
 */
@FunctionalInterface
public interface Deserializer<T> {

    /**
     * Convert a JSON value into an instance of {@code T}.
     *
     * @param value the on-demand value to deserialize (it is consumed when it is an object or
     *        array by the default deserializers)
     * @return the deserialized object
     * @throws SimdjsonError if the value cannot be deserialized as {@code T}
     */
    T deserialize(OnDemandValue value);
}