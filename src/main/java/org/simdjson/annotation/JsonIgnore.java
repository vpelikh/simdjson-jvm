package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a record component or POJO field to be skipped by the reflection-based
 * {@code JsonSerializer} and {@link org.simdjson.ondemand.StdDeserializer}.
 *
 * <p>Mirrors the C++ {@code annotations.h} skip family:
 * <ul>
 *   <li>{@code simdjson::skip} — both directions; use the defaults.</li>
 *   <li>{@code simdjson::skip_serializing} — use {@code @JsonIgnore(deserialize = false)}.</li>
 *   <li>{@code simdjson::skip_deserializing} — use {@code @JsonIgnore(serialize = false)}.</li>
 * </ul>
 *
 * <p>Example:
 *
 * <pre>{@code
 * record Config(@JsonName("cache_size") int size, @JsonIgnore String secret) {}
 * record OneWay(String name, @JsonIgnore(serialize = false) String password) {}
 * }</pre>
 *
 * <p>When deserialization is skipped, the component/field is left at its default and a matching
 * JSON key is treated as unknown for {@link JsonDenyUnknownFields}. When serialization is skipped,
 * the member is omitted from the produced JSON.
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD})
public @interface JsonIgnore {

    /**
     * Whether the annotated member is omitted from serialized JSON.
     *
     * @return true to skip serialization (the default)
     */
    boolean serialize() default true;

    /**
     * Whether the annotated member is skipped during deserialization.
     *
     * @return true to skip deserialization (the default)
     */
    boolean deserialize() default true;
}