package org.simdjson.convert;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.ondemand.Deserializer;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;
import org.simdjson.ondemand.StdDeserializer;

import java.lang.reflect.Type;

/**
 * Java analogue of the C++ compile-time JSON facilities
 * ({@code compile_time_json.h}, {@code generic/ondemand/compile_time_accessors.h}) — issue #6.
 *
 * <p>In C++26, {@code simdjson::compile_time::parse_json<json_str>()} and the {@code ""_json} literal
 * parse a JSON document <em>at compile time</em> and materialize it as a native, typed C++ value;
 * {@code path_accessor<T, ".emails[0]">::extract_field} validates a JSON path against the reflected
 * struct at compile time and then navigates with no runtime parsing overhead.
 *
 * <p>Java cannot run code at compile time, so the accepted analog (documented in issue #6) is:
 * <ul>
 *   <li>the {@code json_str} non-type template parameter becomes an ordinary {@link String} parameter
 *       (typically a constant or text block); the JSON is parsed with the normal on-demand parser;</li>
 *   <li>the "native typed value" becomes a Java record (or POJO) populated through
 *       {@code StdDeserializer}, i.e. the same typed reader the issue accepts as the runtime
 *       equivalent;</li>
 *   <li>the compile-time path accessor becomes {@link #extract(OnDemandValue, String, Class)} /
 *       {@link #extract(OnDemandValue, String, TypeReference)}, which navigate a JSONPath or JSON
 *       pointer and deserialize the result to the requested type.</li>
 * </ul>
 *
 * <p>Example — a typed reader for a known JSON shape:
 *
 * <pre>{@code
 * record Point(int x, int y) {}
 *
 * Point p = CompileTimeJson.parse("{\"x\":1,\"y\":2}", Point.class);
 *
 * // Typed path access, the Java analogue of path_accessor<T, ".points[0]">.
 * Point first = CompileTimeJson.extract(doc, "$.points[0]", Point.class);
 * }</pre>
 *
 * <p>Unlike the C++ compile-time path, the path string is not validated against the type at build
 * time; it is validated at runtime and a malformed path raises the same
 * {@link org.simdjson.ErrorCode#INVALID_JSON_POINTER} the on-demand API raises. The supported path
 * subset (an optional leading {@code $}, {@code .field} segments, bracket-quoted keys
 * {@code ["field"]} and {@code [n]} indexes) matches the C++ {@code path_accessor} and is parsed by
 * {@link #navigate(OnDemandValue, String)} rather than the narrower on-demand key syntax.
 *
 * <p><b>Experimental:</b> like the C++ originals, this API is subject to change.
 */
public final class CompileTimeJson {

    private CompileTimeJson() {
    }

    /**
     * Parse a JSON string literal into a typed record/POJO. The Java analogue of
     * {@code simdjson::compile_time::parse_json<json_str>()} when the target type is a record matching
     * the document shape.
     *
     * @param jsonLiteral the JSON text (the C++ {@code json_str} template argument)
     * @param type the target record/POJO/scalar type
     * @param <T> the target type
     * @return the parsed value
     */
    public static <T> T parse(String jsonLiteral, Class<T> type) {
        return JsonConverter.fromJson(jsonLiteral, type);
    }

    /**
     * Parse a JSON string literal into a typed (possibly generic) target such as
     * {@code List<Point>}.
     *
     * @param jsonLiteral the JSON text
     * @param type the target type reference
     * @param <T> the target type
     * @return the parsed value
     */
    public static <T> T parse(String jsonLiteral, TypeReference<T> type) {
        return JsonConverter.fromJson(jsonLiteral, type);
    }

    /**
     * Read the value at a JSONPath expression and deserialize it to {@code type}. The Java analogue
     * of a C++ compile-time {@code path_accessor<T, Path>::extract_field}.
     *
     * @param document the root value to navigate
     * @param jsonPath the JSONPath expression (for example {@code "$.points[0].x"})
     * @param type the target type
     * @param <T> the target type
     * @return the deserialized value
     */
    public static <T> T extract(OnDemandValue document, String jsonPath, Class<T> type) {
        return extract(document, jsonPath, (Type) type);
    }

    /**
     * Read the value at a JSONPath expression and deserialize it to a (possibly generic) type.
     *
     * @param document the root value to navigate
     * @param jsonPath the JSONPath expression
     * @param type the target type reference
     * @param <T> the target type
     * @return the deserialized value
     */
    public static <T> T extract(OnDemandValue document, String jsonPath, TypeReference<T> type) {
        return extract(document, jsonPath, type.getType());
    }

    /**
     * Read the value at a JSONPath expression and deserialize it to a fully reified {@link Type}.
     *
     * <p>The path subset matches the C++ {@code path_accessor}: an optional leading {@code $},
     * {@code .field} segments, bracket-quoted keys ({@code ["field"]}, including dots inside the
     * quotes) and {@code [n]} array indexes, in any combination. This is a superset of the on-demand
     * {@link OnDemandValue#atPath(String)} key syntax, which does not accept bracket-quoted keys.
     *
     * @param document the root value to navigate
     * @param jsonPath the JSONPath expression
     * @param type the target type
     * @param <T> the target type
     * @return the deserialized value
     */
    @SuppressWarnings("unchecked")
    public static <T> T extract(OnDemandValue document, String jsonPath, Type type) {
        Deserializer<?> deserializer = StdDeserializer.forType(type);
        return (T) navigate(document, jsonPath).deserialize(deserializer);
    }

    /**
     * Navigate {@code document} along a JSONPath expression, returning the addressed value.
     *
     * <p>Supports an optional leading {@code $}, {@code .field} segments and bracket forms
     * {@code ["field"]} (quoted key) and {@code [n]} (array index).
     *
     * @param document the root value
     * @param jsonPath the path expression
     * @return the addressed value
     * @throws org.simdjson.SimdjsonError if a segment does not match the JSON
     */
    public static OnDemandValue navigate(OnDemandValue document, String jsonPath) {
        if (jsonPath == null || jsonPath.isEmpty()) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        int i = 0;
        if (jsonPath.charAt(i) == '$') {
            i++;
        }
        OnDemandValue current = document;
        while (i < jsonPath.length()) {
            char c = jsonPath.charAt(i);
            if (c == '.') {
                i++;
                int start = i;
                while (i < jsonPath.length() && jsonPath.charAt(i) != '.' && jsonPath.charAt(i) != '[') {
                    i++;
                }
                if (i == start) {
                    throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
                }
                current = current.atKey(jsonPath.substring(start, i));
            } else if (c == '[') {
                i++;
                if (i >= jsonPath.length()) {
                    throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
                }
                if (jsonPath.charAt(i) == '"' || jsonPath.charAt(i) == '\'') {
                    char quote = jsonPath.charAt(i);
                    i++;
                    StringBuilder key = new StringBuilder();
                    while (i < jsonPath.length() && jsonPath.charAt(i) != quote) {
                        if (jsonPath.charAt(i) == '\\' && i + 1 < jsonPath.length()) {
                            i++;
                        }
                        key.append(jsonPath.charAt(i));
                        i++;
                    }
                    if (i >= jsonPath.length()) {
                        throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
                    }
                    i++; // closing quote
                    if (i >= jsonPath.length() || jsonPath.charAt(i) != ']') {
                        throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
                    }
                    i++; // ]
                    current = current.atKey(key.toString());
                } else {
                    int start = i;
                    while (i < jsonPath.length() && Character.isDigit(jsonPath.charAt(i))) {
                        i++;
                    }
                    if (i == start || i >= jsonPath.length() || jsonPath.charAt(i) != ']') {
                        throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
                    }
                    long index;
                    try {
                        index = Long.parseLong(jsonPath.substring(start, i));
                    } catch (NumberFormatException e) {
                        // The index does not fit a long: report it as an out-of-range access rather
                        // than leaking a raw NumberFormatException.
                        throw new SimdjsonError(ErrorCode.INDEX_OUT_OF_BOUNDS);
                    }
                    i++; // ]
                    current = current.at(index);
                }
            } else {
                throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
            }
        }
        return current;
    }

    /**
     * Read the value at an RFC 6901 JSON pointer and deserialize it to {@code type}.
     *
     * @param document the root value to navigate
     * @param jsonPointer the RFC 6901 pointer (for example {@code "/points/0/x"})
     * @param type the target type
     * @param <T> the target type
     * @return the deserialized value
     */
    public static <T> T extractPointer(OnDemandValue document, String jsonPointer, Class<T> type) {
        return extractPointer(document, jsonPointer, (Type) type);
    }

    /**
     * Read the value at an RFC 6901 JSON pointer and deserialize it to a fully reified {@link Type}.
     *
     * @param document the root value to navigate
     * @param jsonPointer the RFC 6901 pointer
     * @param type the target type
     * @param <T> the target type
     * @return the deserialized value
     */
    @SuppressWarnings("unchecked")
    public static <T> T extractPointer(OnDemandValue document, String jsonPointer, Type type) {
        // Delegate pointer navigation to the on-demand API (its atPointer implements RFC 6901), then
        // deserialize the addressed value as the requested type.
        Deserializer<?> deserializer = StdDeserializer.forType(type);
        return (T) document.atPointer(jsonPointer).deserialize(deserializer);
    }

    /**
     * Parse a JSON literal and immediately extract a typed sub-value, owning and closing the parser.
     *
     * @param jsonLiteral the JSON text
     * @param jsonPath the JSONPath expression
     * @param type the target type
     * @param <T> the target type
     * @return the deserialized sub-value
     */
    public static <T> T extractFrom(String jsonLiteral, String jsonPath, Class<T> type) {
        try (OnDemandParser parser = new OnDemandParser()) {
            return extract(parser.iterate(jsonLiteral).getValue(), jsonPath, type);
        }
    }

    /**
     * A typed reader for a known JSON shape, the Java analogue of a reflected C++ accessor closure.
     * A reader owns the navigation from a root value to a value of type {@code T}.
     *
     * @param <T> the produced type
     */
    @FunctionalInterface
    public interface TypedReader<T> {

        /**
         * Read a value of type {@code T} from the given document/value.
         *
         * @param root the root value
         * @return the read value
         */
        T read(OnDemandValue root);
    }

    /**
     * Build a {@link TypedReader} that extracts the JSONPath {@code jsonPath} as {@code type}.
     *
     * @param jsonPath the JSONPath expression
     * @param type the target type
     * @param <T> the target type
     * @return a reader performing the typed access
     */
    public static <T> TypedReader<T> reader(String jsonPath, Class<T> type) {
        return root -> extract(root, jsonPath, type);
    }
}