package org.simdjson.annotation;

import org.simdjson.ondemand.StdDeserializer;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Overrides the JSON key used when (de)serializing a record component or POJO property with the
 * reflection-based {@link StdDeserializer#forClass(Class)} and
 * {@code org.simdjson.builder.JsonSerializer}.
 *
 * <p>By default the JSON key equals the Java component/property name. Annotate a component to use
 * a different key, mirroring the C++ {@code rename<"name">} annotation ({@code annotations.h}); the
 * override applies to both the deserialization key and the serialized key.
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