package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Inline the members of the annotated nested type into the enclosing JSON object.
 *
 * <p>Mirrors the C++ {@code simdjson::flatten} annotation ({@code annotations.h}): the members of
 * the nested structure are (de)serialized as if they were members of the enclosing structure, so
 * {@code {"id":1,"limit":10,"offset":0}} rather than {@code {"id":1,"page":{"limit":10,"offset":0}}}.
 * The nested type's own annotations ({@link JsonNaming}, {@link JsonDefaultValue}, ...) apply to its
 * members.
 *
 * <p>The annotated member must be of a record or POJO type (not a reference/cyclic back to the
 * enclosing type).
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD})
public @interface JsonFlatten {
}