package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * (De)serialize the annotated type as its single non-ignored member.
 *
 * <p>Mirrors the C++ {@code simdjson::transparent} annotation ({@code annotations.h}): a structure
 * with exactly one data member not annotated with {@code skip} is (de)serialized as that member
 * alone. A Java record with one component such as {@code record UserId(long value) {}} then maps to
 * the bare JSON value {@code 42} rather than {@code {"value":42}}.
 *
 * <p>The type must have exactly one non-skipped member; otherwise an
 * {@link IllegalArgumentException} is raised when a serializer/deserializer plan is built.
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface JsonTransparent {
}