package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Applies a naming convention to every member of the annotated record, class or enum.
 *
 * <p>Mirrors the C++ {@code simdjson::rename_all<case_style::...>} annotation
 * ({@code annotations.h}), which applies to structures and enumerations. An explicit {@link JsonName}
 * on a member takes precedence.
 *
 * <pre>{@code
 * @JsonNaming(CaseStyle.CAMEL_CASE)
 * record CamelCase(String first_name, int user_id, @JsonName("KEEP") int explicit_name) {}
 * }</pre>
 *
 * <p>For enums, the convention is applied to the constant names, mirroring the C++ behavior.
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface JsonNaming {

    /**
     * The convention applied to member names before they become JSON keys.
     *
     * @return the case style
     */
    CaseStyle value();
}