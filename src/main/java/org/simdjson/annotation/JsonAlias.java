package org.simdjson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Additional JSON keys accepted when deserializing the annotated record component or POJO field.
 *
 * <p>Mirrors the C++ {@code simdjson::alias<"a", "b">} annotation ({@code annotations.h}). The
 * aliases are accepted <em>in addition to</em> the regular key (the component/field name, or a
 * {@link JsonName} override). Serialization always uses the regular key. If the JSON object
 * contains more than one of the accepted names, which one wins is unspecified.
 *
 * <pre>{@code
 * record Person(@JsonAlias({"userName", "login"}) String user_name, int age) {}
 * }</pre>
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD})
public @interface JsonAlias {

    /**
     * The additional JSON keys to accept while deserializing.
     *
     * @return the alias keys; at least one
     */
    String[] value();
}