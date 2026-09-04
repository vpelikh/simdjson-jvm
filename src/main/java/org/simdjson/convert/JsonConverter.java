package org.simdjson.convert;

import org.simdjson.SimdjsonError;
import org.simdjson.dom.DomElement;
import org.simdjson.ondemand.Deserializer;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;
import org.simdjson.ondemand.StdDeserializer;

import java.lang.reflect.Type;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Generic JSON-to-POJO conversion, the Java analogue of the C++ {@code simdjson::convert} /
 * {@code simdjson::from} facade ({@code convert.h}, {@code convert-inl.h}).
 *
 * <p>The C++ facade hides a per-call {@code auto_parser} (an on-demand parser plus document) behind
 * a single expression such as {@code convert::from(json).get<Car>()}. Java has no equivalent for a
 * whole-document conversion, so this class exposes static entry points that own and close a
 * short-lived {@link OnDemandParser} for the duration of a call:
 *
 * <pre>{@code
 * record Point(int x, int y) {}
 *
 * Point p = JsonConverter.fromJson("{\"x\":1,\"y\":2}", Point.class);
 * List<Point> ps = JsonConverter.fromJson("[{\"x\":1,\"y\":2}]",
 *         new TypeReference<List<Point>>() {});
 * }</pre>
 *
 * <p>The actual conversion is delegated to {@link StdDeserializer#forType(java.lang.reflect.Type)},
 * so records/POJOs (with the {@code org.simdjson.annotation} binding annotations, for example
 * {@link org.simdjson.annotation.JsonName} / {@link org.simdjson.annotation.JsonIgnore}), built-in
 * scalars, {@code List}/{@code Set}/{@code Map}, {@code Optional}, enums and nested aggregates
 * behave exactly as in the on-demand API. This class is deliberately a thin, cached facade over that
 * machinery rather than a second deserializer: behavior stays consistent with
 * {@code org.simdjson.ondemand.StdDeserializer}. In particular, the supported scalar set is exactly
 * that of {@code StdDeserializer}: the numeric primitives ({@code byte}/{@code short}/{@code int}/
 * {@code long}/{@code float}/{@code double}), {@code boolean}, {@code char} and {@code String}
 * (plus enums and the container/{@code Optional} types).
 *
 * <p>Deserializers are immutable and thread-safe, so they are built once per type and cached. The
 * per-call {@link OnDemandParser} itself is <em>not</em> thread-safe, but it never escapes a call.
 *
 * <p><b>Missing and extra fields.</b> Extra JSON fields not present among a record's components or a
 * POJO's fields are ignored. A missing field is an error ({@link org.simdjson.ErrorCode#NO_SUCH_FIELD})
 * for a non-{@code Optional} record component, and {@code Optional.empty()} for an {@code Optional}
 * component; a missing POJO field is left at its default.
 */
public final class JsonConverter {

    /**
     * Cache of built deserializers keyed by the reified type. {@link Deserializer}s are immutable
     * and safe to reuse across calls and threads, so building them once avoids per-call reflection.
     * The plans behind them are already cached by {@link StdDeserializer}; this map avoids the
     * small per-call dispatch/plan-lookup overhead and keeps a stable instance per type.
     */
    private static final ConcurrentMap<Type, Deserializer<?>> DESERIALIZERS = new ConcurrentHashMap<>();

    private JsonConverter() {
        // static facade
    }

    // ------------------------------------------------------------------
    // Class-based entry points
    // ------------------------------------------------------------------

    /**
     * Parse a JSON {@code String} and deserialize it as {@code type}.
     *
     * @param json the JSON document
     * @param type the target class (a record, POJO, enum, or built-in scalar type)
     * @param <T>  the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the JSON is malformed or does not match {@code type}
     */
    public static <T> T fromJson(String json, Class<T> type) {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(type, "type");
        return convert(json, deserializerFor(type));
    }

    /**
     * Parse JSON {@code byte}s and deserialize them as {@code type}.
     *
     * <p>The bytes are interpreted as UTF-8, matching {@link OnDemandParser#iterate(byte[])}.
     *
     * @param json the JSON document bytes (UTF-8)
     * @param type the target class
     * @param <T>  the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the JSON is malformed or does not match {@code type}
     */
    public static <T> T fromJson(byte[] json, Class<T> type) {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(type, "type");
        return convert(json, deserializerFor(type));
    }

    // ------------------------------------------------------------------
    // Generic (TypeReference) entry points
    // ------------------------------------------------------------------

    /**
     * Parse a JSON {@code String} and deserialize it as the captured generic type.
     *
     * @param json the JSON document
     * @param type a type token capturing the target type, e.g.
     *        {@code new TypeReference<List<Person>>() {}}
     * @param <T>  the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the JSON is malformed or does not match the type
     */
    public static <T> T fromJson(String json, TypeReference<T> type) {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(type, "type");
        return convert(json, deserializerFor(type.getType()));
    }

    /**
     * Parse JSON {@code byte}s and deserialize them as the captured generic type.
     *
     * @param json the JSON document bytes (UTF-8)
     * @param type a type token capturing the target type
     * @param <T>  the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the JSON is malformed or does not match the type
     */
    public static <T> T fromJson(byte[] json, TypeReference<T> type) {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(type, "type");
        return convert(json, deserializerFor(type.getType()));
    }

    // ------------------------------------------------------------------
    // DOM / on-demand interop
    // ------------------------------------------------------------------

    /**
     * Deserialize an already-parsed {@link DomElement} as {@code type}.
     *
     * <p>The element is re-serialized to compact JSON and parsed through the same on-demand path as
     * {@link #fromJson(String, Class)}, so DOM-sourced and text-sourced conversion produce identical
     * results. Prefer a direct text call when you only have JSON text; use this overload when you
     * have already navigated to a sub-element of a DOM document (for example via
     * {@link DomElement#atPath(String)}).
     *
     * @param element the DOM element to convert (its subtree is used)
     * @param type    the target class
     * @param <T>     the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the element is invalid or does not match {@code type}
     */
    public static <T> T fromDom(DomElement element, Class<T> type) {
        Objects.requireNonNull(element, "element");
        Objects.requireNonNull(type, "type");
        return convert(element.toJsonString(), deserializerFor(type));
    }

    /**
     * Deserialize an already-parsed {@link DomElement} as the captured generic type.
     *
     * @param element the DOM element to convert
     * @param type    a type token capturing the target type
     * @param <T>     the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the element is invalid or does not match the type
     */
    public static <T> T fromDom(DomElement element, TypeReference<T> type) {
        Objects.requireNonNull(element, "element");
        Objects.requireNonNull(type, "type");
        return convert(element.toJsonString(), deserializerFor(type.getType()));
    }

    /**
     * Deserialize an on-demand document as {@code type}.
     *
     * <p>This does not copy the document: it consumes the root value through the document's own
     * parser, exactly like {@link OnDemandDocument#deserialize(Deserializer)}. The caller keeps
     * ownership of the document's parser.
     *
     * @param document the on-demand document
     * @param type     the target class
     * @param <T>      the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the document cannot be deserialized as {@code type}
     */
    public static <T> T fromOnDemand(OnDemandDocument document, Class<T> type) {
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(type, "type");
        return document.deserialize(deserializerFor(type));
    }

    /**
     * Deserialize an on-demand document as the captured generic type.
     *
     * @param document the on-demand document
     * @param type     a type token capturing the target type
     * @param <T>      the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the document cannot be deserialized as the type
     */
    public static <T> T fromOnDemand(OnDemandDocument document, TypeReference<T> type) {
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(type, "type");
        return document.deserialize(deserializerFor(type.getType()));
    }

    /**
     * Deserialize an on-demand value as {@code type}.
     *
     * <p>Use this to convert a value reached by navigation (for example
     * {@link OnDemandValue#atKey(String)}), mirroring the C++ {@code auto_parser::get<T>()} on a
     * {@code simdjson_result<value>}.
     *
     * @param value the on-demand value
     * @param type  the target class
     * @param <T>   the target type
     * @return the deserialized instance
     * @throws SimdjsonError if the value cannot be deserialized as {@code type}
     */
    public static <T> T fromOnDemand(OnDemandValue value, Class<T> type) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(type, "type");
        return value.deserialize(deserializerFor(type));
    }

    // ------------------------------------------------------------------
    // Deserializer access
    // ------------------------------------------------------------------

    /**
     * The cached {@link Deserializer} for the given class, for reuse with the on-demand API.
     *
     * @param type the target class
     * @param <T>  the target type
     * @return the deserializer
     * @throws IllegalArgumentException if no deserializer is known for the type
     */
    public static <T> Deserializer<T> deserializerFor(Class<T> type) {
        Objects.requireNonNull(type, "type");
        return deserializerFor((Type) type);
    }

    /**
     * The cached {@link Deserializer} for the given (possibly generic) type.
     *
     * <p>This is the shared dispatch used by every entry point. It builds the deserializer with
     * {@link StdDeserializer#forType(java.lang.reflect.Type)} on first use and caches it.
     *
     * @param type the target type
     * @param <T>  the target type
     * @return the deserializer
     * @throws IllegalArgumentException if no deserializer is known for the type
     */
    @SuppressWarnings("unchecked")
    public static <T> Deserializer<T> deserializerFor(Type type) {
        Objects.requireNonNull(type, "type");
        Deserializer<?> cached = DESERIALIZERS.get(type);
        if (cached != null) {
            return (Deserializer<T>) cached;
        }
        Deserializer<?> built = StdDeserializer.forType(type);
        Deserializer<?> existing = DESERIALIZERS.putIfAbsent(type, built);
        return (Deserializer<T>) (existing != null ? existing : built);
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private static <T> T convert(String json, Deserializer<T> deserializer) {
        try (OnDemandParser parser = new OnDemandParser()) {
            return parser.iterate(json).deserialize(deserializer);
        }
    }

    private static <T> T convert(byte[] json, Deserializer<T> deserializer) {
        try (OnDemandParser parser = new OnDemandParser()) {
            return parser.iterate(json).deserialize(deserializer);
        }
    }
}