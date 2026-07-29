package org.simdjson.annotation;

import org.simdjson.ondemand.StdDeserializer;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Overrides the JSON key used when deserializing a record component or POJO property with the
 * reflection-based {@link StdDeserializer#forClass(Class)}.
 *
 * <p>By default the JSON key equals the Java component/property name. Annotate a component to use
 * a different key, mirroring the C++ {@code get_json_key_name} customization for reflected
 * deserialization:
 *
 * <pre>{@code
 * record Person(@JsonName("full_name") String name, int age) {}
 * }</pre>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD})
public @interface JsonName {

    /**
     * The JSON key to match for the annotated component or property.
     *
     * @return the key
     */
    String value();
}