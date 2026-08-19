package org.simdjson.convert;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;

/**
 * Captures a full generic {@link Type} at compile time so that {@link JsonConverter} can
 * deserialize parameterized types (for example {@code List<Person>} or
 * {@code Map<String, Point>}) that a plain {@code Class} token erases.
 *
 * <p>Create an anonymous subclass, exactly as with the well-known "type token" idiom:
 *
 * <pre>{@code
 * List<Person> people = JsonConverter.fromJson(json, new TypeReference<List<Person>>() {});
 * }</pre>
 *
 * <p>The generic superclass of the anonymous subclass reifies the type argument, which this class
 * exposes through {@link #getType()}.
 *
 * @param <T> the captured type
 */
public abstract class TypeReference<T> {

    private final Type type;

    /**
     * Capture the type argument supplied by the concrete subclass.
     *
     * @throws IllegalArgumentException if instantiated without a concrete type argument
     *         (for example {@code new TypeReference<Object>() {}} where the superclass is not
     *         parameterized)
     */
    protected TypeReference() {
        Type superclass = getClass().getGenericSuperclass();
        if (superclass instanceof ParameterizedType pt) {
            this.type = pt.getActualTypeArguments()[0];
        } else {
            throw new IllegalArgumentException(
                    "TypeReference must be created with a concrete type argument, e.g. "
                            + "new TypeReference<List<Person>>() {}");
        }
    }

    /**
     * The captured, fully reified type.
     *
     * @return the captured type
     */
    public Type getType() {
        return type;
    }

    @Override
    public String toString() {
        return "TypeReference<" + type.getTypeName() + ">";
    }
}