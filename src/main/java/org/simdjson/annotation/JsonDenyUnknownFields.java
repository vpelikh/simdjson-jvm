package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Fails deserialization when the JSON object contains a key that does not map to any member of the
 * annotated type.
 *
 * <p>Mirrors the C++ {@code simdjson::deny_unknown_fields} annotation ({@code annotations.h}).
 * Deserialization then fails with {@link org.simdjson.ErrorCode#UNKNOWN_FIELD} for any key that is
 * not consumed into a member, including the keys of skipped members.
 *
 * <p>When absent, unknown keys are silently ignored (the default behavior, matching ordinary
 * simdjson deserialization).
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface JsonDenyUnknownFields {
}