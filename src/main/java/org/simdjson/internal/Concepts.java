package org.simdjson.internal;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Java analogue of the C++ {@code concepts.h} detection constraints (issue #6).
 *
 * <p>Upstream simdjson uses C++20 concepts to decide, at compile time, how a type is deserialized
 * and serialized: appendable containers, string-keyed maps, indexable containers, string-like
 * types, pairs, optionals and the {@code tag_invoke} customization point. Java has no concepts, so
 * each constraint becomes the closest runtime predicate: an {@code instanceof}/interface check or a
 * reflection test on the raw type. This class is the single place documenting that mapping.
 *
 * <h2>Mapping</h2>
 * <table>
 *   <caption>C++ concept to Java runtime check</caption>
 *   <tr><th>C++ ({@code concepts.h})</th><th>Java check</th></tr>
 *   <tr><td>{@code details::supports_emplace_back} / {@code supports_emplace} /
 *       {@code supports_push_back} / {@code supports_add} / {@code supports_push} /
 *       {@code supports_append} / {@code supports_insert} / {@code supports_op_append}</td>
 *       <td>{@link #isAppendableContainer(Type)}: a {@link Collection} (all append through
 *       {@link Collection#add(Object)})</td></tr>
 *   <tr><td>{@code appendable_containers}</td>
 *       <td>{@link #isAppendableContainer(Type)}: a {@link Collection} that is not a
 *       string-keyed map</td></tr>
 *   <tr><td>{@code returns_reference}</td>
 *       <td>{@link #returnsReference(Type)}: always {@code false}; Java's
 *       {@link Collection#add(Object)} returns {@code boolean}, not a reference</td></tr>
 *   <tr><td>{@code is_pair}</td><td>{@link #isPair(Class)}: {@link Map.Entry} (wired into the serializer for map-entry values)</td></tr>
 *   <tr><td>{@code string_view_like}</td>
 *       <td>{@link #isStringViewLike(Class)}: a {@link CharSequence} that is not a
 *       {@code char[]}</td></tr>
 *   <tr><td>{@code constructible_from_string_view}</td>
 *       <td>{@link #isConstructibleFromStringView(Class)}: a class with a public {@code (String)}
 *       constructor</td></tr>
 *   <tr><td>{@code constructible_from_u8string_view}</td>
 *       <td>{@link #isConstructibleFromBytes(Class)}: a class with a public {@code (byte[])}
 *       constructor (Java has no {@code char8_t}; UTF-8 arrives as {@code byte[]})</td></tr>
 *   <tr><td>{@code string_view_keyed_map}</td>
 *       <td>{@link #isStringKeyedMap(Type)}: a {@link Map} with string-compatible keys</td></tr>
 *   <tr><td>{@code smart_pointer}</td>
 *       <td>{@link #isSmartPointer(Class)}: no Java equivalent, always {@code false}</td></tr>
 *   <tr><td>{@code optional_type}</td><td>{@link #isOptional(Type)}: {@link Optional}</td></tr>
 *   <tr><td>{@code string_like}</td>
 *       <td>{@link #isStringLike(Class)}: a {@link String} or {@link CharSequence} (the serializer
 *       matches these directly with {@code instanceof CharSequence})</td></tr>
 *   <tr><td>{@code container_but_not_string}</td>
 *       <td>{@link #isContainerButNotString(Type)}: a {@link Collection} that is not string-like,
 *       not a string-keyed map and not an optional</td></tr>
 *   <tr><td>{@code indexable_container}</td>
 *       <td>{@link #isIndexableContainer(Type)}: a {@link List} (random access by index, no key
 *       type, not a string)</td></tr>
 *   <tr><td>{@code tag_invocable} / {@code nothrow_tag_invocable}</td>
 *       <td>{@link #isTagInvocable()}: no runtime predicate; the Java customization point is a
 *       custom {@link org.simdjson.ondemand.Deserializer} (reading) plus an explicit serializer
 *       (writing), which Java resolves statically rather than by concept</td></tr>
 * </table>
 *
 * <p>Five predicates are wired into dispatch: {@code StdDeserializer.forType} uses
 * {@link #isOptional}, {@link #isStringKeyedMap}, {@link #isAppendableContainer} and
 * {@link #isConstructibleFromStringView} to route a component (instantiating a concrete
 * {@code ArrayList}/{@code HashSet}/{@code LinkedHashMap} subtype when one is declared, and reading a
 * newtype from a JSON string), and {@code JsonSerializer} uses {@link #isPair} (map-entry values).
 * The remainder ({@link #isStringLike}, {@link #isStringViewLike}, {@link #isContainerButNotString},
 * {@link #isIndexableContainer}, {@link #isConstructibleFromBytes}, {@link #returnsReference},
 * {@link #isTagInvocable}, {@link #isSmartPointer}) are not reached by a production decision: they
 * document the C++ constraint and its closest Java check and are exercised only by the unit tests.
 * ({@link #isStringLike} is used internally by two of them.) {@code smart_pointer} and
 * {@code tag_invocable} have no Java equivalent at all.
 */
public final class Concepts {

    private Concepts() {
    }

    /**
     * Java analogue of the C++ {@code appendable_containers}: whether a type can receive appended
     * elements, i.e. is a {@link Collection}.
     *
     * @param type the type to test
     * @return true when the type is a {@link Collection}
     */
    public static boolean isAppendableContainer(Type type) {
        Class<?> raw = rawClass(type);
        return raw != null && Collection.class.isAssignableFrom(raw);
    }

    /**
     * Java analogue of the C++ {@code returns_reference}. Always {@code false}: Java collections
     * append through {@link Collection#add(Object)}, which returns {@code boolean}, not a reference
     * to the inserted element. Present to document the mapping.
     *
     * @param type the type to test
     * @return always {@code false}
     */
    public static boolean returnsReference(Type type) {
        return false;
    }

    /**
     * Java analogue of the C++ {@code string_view_keyed_map}: a {@link Map} whose key type is
     * string-compatible. A raw or untyped {@link Map} is accepted (its keys default to
     * {@link Object}).
     *
     * @param type the type to test
     * @return true when the type is a {@link Map} with string-compatible keys
     */
    public static boolean isStringKeyedMap(Type type) {
        Class<?> raw = rawClass(type);
        if (raw == null || !Map.class.isAssignableFrom(raw)) {
            return false;
        }
        if (type instanceof ParameterizedType pt) {
            Type key = pt.getActualTypeArguments()[0];
            Class<?> keyRaw = rawClass(key);
            return keyRaw == null || keyRaw == Object.class || CharSequence.class.isAssignableFrom(keyRaw);
        }
        return true;
    }

    /**
     * Java analogue of the C++ {@code optional_type}.
     *
     * @param type the type to test
     * @return true when the type is {@link Optional}
     */
    public static boolean isOptional(Type type) {
        return rawClass(type) == Optional.class;
    }

    /**
     * Java analogue of the C++ {@code is_pair}: whether a class is a {@link Map.Entry}.
     *
     * @param type the class to test
     * @return true when the class is a {@link Map.Entry}
     */
    public static boolean isPair(Class<?> type) {
        return type != null && Map.Entry.class.isAssignableFrom(type);
    }

    /**
     * Java analogue of the C++ {@code string_view_like}: a {@link CharSequence} (string-like for
     * the purpose of key matching) that is not a raw {@code char[]}.
     *
     * @param type the class to test
     * @return true when the class is a {@link CharSequence} but not {@code char[]}
     */
    public static boolean isStringViewLike(Class<?> type) {
        return type != null && CharSequence.class.isAssignableFrom(type) && type != char[].class;
    }

    /**
     * Java analogue of the C++ {@code constructible_from_string_view}: whether a non-abstract class
     * has a public {@code (String)} constructor and is not {@link String} itself.
     *
     * @param type the class to test
     * @return true when the class can be built from a {@link String}
     */
    public static boolean isConstructibleFromStringView(Class<?> type) {
        return constructibleFrom(type, String.class) && type != String.class;
    }

    /**
     * Java analogue of the C++ {@code constructible_from_u8string_view}: Java has no
     * {@code char8_t}/{@code u8string_view}, so UTF-8 input arrives as a {@code byte[]}; a class
     * with a public {@code (byte[])} constructor and not {@code byte[]} itself maps here.
     *
     * @param type the class to test
     * @return true when the class can be built from a {@code byte[]}
     */
    public static boolean isConstructibleFromBytes(Class<?> type) {
        return constructibleFrom(type, byte[].class) && type != byte[].class;
    }

    /**
     * Java analogue of the C++ {@code string_like}: a type serialized as a JSON string rather than
     * as a container. In Java this is a {@link CharSequence} (including {@link String}).
     *
     * @param type the class to test
     * @return true when the class is string-like
     */
    public static boolean isStringLike(Class<?> type) {
        return type != null && CharSequence.class.isAssignableFrom(type);
    }

    /**
     * Java analogue of the C++ {@code container_but_not_string}: an input container that is not
     * string-like, not a string-keyed map and not an optional.
     *
     * @param type the type to test
     * @return true when the type is such a container
     */
    public static boolean isContainerButNotString(Type type) {
        Class<?> raw = rawClass(type);
        return raw != null && Collection.class.isAssignableFrom(raw)
                && !isStringLike(raw) && !isStringKeyedMap(type) && !isOptional(type);
    }

    /**
     * Java analogue of the C++ {@code indexable_container}: a random-access container that is not
     * string-like and has no key type. In Java this is a {@link List} (which supports
     * {@code get(int)} and has no key type); maps, sets and strings are excluded.
     *
     * @param type the type to test
     * @return true when the type is an indexable container
     */
    public static boolean isIndexableContainer(Type type) {
        Class<?> raw = rawClass(type);
        if (raw == null || !List.class.isAssignableFrom(raw)) {
            return false;
        }
        return !isStringLike(raw) && !Map.class.isAssignableFrom(raw);
    }

    /**
     * The C++ {@code tag_invocable}/{@code nothrow_tag_invocable} customization point has no
     * runtime predicate in Java: a custom (de)serializer is passed explicitly as a
     * {@link org.simdjson.ondemand.Deserializer} (reading) or supplied to the serializer (writing),
     * so the compiler resolves it statically. Always {@code false}, documented for parity.
     *
     * @return always {@code false}
     */
    public static boolean isTagInvocable() {
        return false;
    }

    /**
     * The C++ {@code smart_pointer} concept has no Java equivalent: Java reference types are used
     * directly. Provided for completeness and to document the gap.
     *
     * @param type the class to test
     * @return always {@code false}
     */
    public static boolean isSmartPointer(Class<?> type) {
        return false;
    }

    private static boolean constructibleFrom(Class<?> type, Class<?> arg) {
        if (type == null || type.isInterface()
                || java.lang.reflect.Modifier.isAbstract(type.getModifiers())) {
            return false;
        }
        try {
            type.getConstructor(arg);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    private static Class<?> rawClass(Type type) {
        if (type instanceof Class<?> c) {
            return c;
        }
        if (type instanceof ParameterizedType pt) {
            return rawClass(pt.getRawType());
        }
        return null;
    }
}
