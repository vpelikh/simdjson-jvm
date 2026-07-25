package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a record component or POJO field to be skipped by the reflection-based
 * {@link JsonSerializer} and {@link org.simdjson.ondemand.StdDeserializer}.
 *
 * <p>Mirrors the C++ {@code simdjson::detail::skip_tag} annotation
 * ({@code annotations.h}): a component/field carrying this annotation is omitted
 * from serialized JSON. For deserialization, an ignored field is simply left at
 * its default and never matched. Example:
 *
 * <pre>{@code
 * record Config(@JsonName("cache_size") int size, @JsonIgnore String secret) {}
 * }</pre>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD})
public @interface JsonIgnore {
}