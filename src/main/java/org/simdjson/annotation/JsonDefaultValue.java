package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A missing JSON key is not an error for the annotated record, class or member.
 *
 * <p>Mirrors the C++ {@code simdjson::default_value} annotation ({@code annotations.h}), which can
 * be applied to a single member or to a whole structure.
 *
 * <ul>
 *   <li>On a member: a missing key leaves the component/field at its default instead of failing.</li>
 *   <li>On a type: a missing key is not an error for any member of that type. Because a Java record
 *       has no per-component default expression visible to reflection, {@code @JsonDefaultValue} on
 *       a type makes every record component optional, yielding the zero/empty default when absent.
 *       For a mutable POJO the field keeps its already-initialized value.</li>
 * </ul>
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.RECORD_COMPONENT, ElementType.FIELD})
public @interface JsonDefaultValue {
}