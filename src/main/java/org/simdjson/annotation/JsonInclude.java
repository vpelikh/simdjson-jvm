package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Controls when the annotated member is written to the serialized JSON.
 *
 * <p>Mirrors the C++ {@code simdjson::skip_serializing_if<predicate>} family
 * ({@code annotations.h}), which uses {@code is_none} (a null/empty {@code optional}) and
 * {@code is_empty} (an empty container or string). Java expresses the same idea with a policy enum.
 *
 * <pre>{@code
 * record Payload(
 *         @JsonInclude(JsonInclude.Include.NON_NULL) String nickname,
 *         @JsonInclude(JsonInclude.Include.NON_EMPTY) java.util.List<String> tags) {}
 * }</pre>
 *
 * <p>This affects serialization only; deserialization is unaffected.
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD})
public @interface JsonInclude {

    /**
     * The serialization inclusion policy.
     */
    enum Include {
        /** Always write the member (the default). */
        ALWAYS,
        /** Skip the member when its value is {@code null} (or an empty {@code Optional}). */
        NON_NULL,
        /**
         * Skip the member when its value is {@code null}, an empty {@code Optional}, an empty
         * {@link CharSequence}, an empty array, or an empty {@link java.util.Collection} or
         * {@link java.util.Map}.
         */
        NON_EMPTY
    }

    /**
     * The policy applied when serializing the annotated member.
     *
     * @return the inclusion policy
     */
    Include value() default Include.ALWAYS;
}