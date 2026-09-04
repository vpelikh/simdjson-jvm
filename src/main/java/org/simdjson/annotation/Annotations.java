package org.simdjson.annotation;

import java.lang.reflect.Array;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/**
 * Shared helpers that apply the {@code org.simdjson.annotation} binding annotations, used by both
 * the reflected deserializer ({@link org.simdjson.ondemand.StdDeserializer}) and serializer
 * ({@code org.simdjson.builder.JsonSerializer}).
 *
 * <p>The C++ originals ({@code annotations.h}) resolve the JSON key for a member at compile time via
 * {@code json_key_name}/{@code json_key_names}: an explicit rename wins, then the enclosing type's
 * rename_all, then the identifier. This class reproduces that precedence at runtime.
 *
 * <p><b>Experimental:</b> like the C++ original, this API is subject to change.
 */
public final class Annotations {

    private Annotations() {
    }

    /**
     * The JSON key for a member: an explicit {@link JsonName} wins, then the enclosing type's
     * {@link JsonNaming} convention, then the Java identifier.
     *
     * @param enclosingType the record/class/enum declaring the member
     * @param memberName the Java member identifier
     * @param explicitRename the member's {@link JsonName}, or {@code null}
     * @return the JSON key
     */
    public static String jsonKey(Class<?> enclosingType, String memberName, JsonName explicitRename) {
        if (explicitRename != null) {
            return explicitRename.value();
        }
        JsonNaming naming = enclosingType == null ? null : enclosingType.getAnnotation(JsonNaming.class);
        if (naming != null) {
            return naming.value().apply(memberName);
        }
        return memberName;
    }

    /**
     * The JSON key for an enum constant: an explicit {@link JsonName} on the constant wins, then the
     * enumeration's {@link JsonNaming} convention, then the Java constant name. Mirrors the C++
     * {@code json_key_name} applied to enumerators.
     *
     * @param enumType the enum class
     * @param constant the constant
     * @return the JSON key
     */
    public static String enumKey(Class<? extends Enum<?>> enumType, Enum<?> constant) {
        JsonName rename;
        try {
            rename = enumType.getField(constant.name()).getAnnotation(JsonName.class);
        } catch (NoSuchFieldException e) {
            rename = null;
        }
        return jsonKey(enumType, constant.name(), rename);
    }

    /**
     * The alias keys accepted in addition to the primary key, in declaration order.
     *
     * @param alias the member's {@link JsonAlias}, or {@code null}
     * @return the alias keys (empty when none)
     */
    public static String[] aliases(JsonAlias alias) {
        return alias == null ? new String[0] : alias.value();
    }

    /**
     * Whether a member marked with {@link JsonIgnore} should be skipped in the requested direction.
     *
     * @param ignore the member's {@link JsonIgnore}, or {@code null}
     * @param serializing {@code true} to test the serialization direction
     * @return true when the member must be skipped in that direction
     */
    public static boolean skip(JsonIgnore ignore, boolean serializing) {
        if (ignore == null) {
            return false;
        }
        return serializing ? ignore.serialize() : ignore.deserialize();
    }

    /**
     * Whether a member is treated as defaulted (a missing key is not an error): either the member
     * carries {@link JsonDefaultValue}, or its enclosing type does.
     *
     * @param enclosingType the record/class declaring the member
     * @param member the member's {@link JsonDefaultValue}, or {@code null}
     * @return true when a missing key is acceptable
     */
    public static boolean defaulted(Class<?> enclosingType, JsonDefaultValue member) {
        return member != null
                || (enclosingType != null && enclosingType.isAnnotationPresent(JsonDefaultValue.class));
    }

    /**
     * Whether a value should be written under the given {@link JsonInclude} policy.
     *
     * @param include the member's {@link JsonInclude}, or {@code null} for {@code ALWAYS}
     * @param value the member value
     * @return true when the member must be included in the serialized JSON
     */
    public static boolean include(JsonInclude include, Object value) {
        JsonInclude.Include policy = include == null ? JsonInclude.Include.ALWAYS : include.value();
        return switch (policy) {
            case ALWAYS -> true;
            case NON_NULL -> !isNull(value);
            case NON_EMPTY -> !isEmpty(value);
        };
    }

    private static boolean isNull(Object value) {
        return value == null || (value instanceof Optional<?> o && o.isEmpty());
    }

    private static boolean isEmpty(Object value) {
        if (isNull(value)) {
            return true;
        }
        if (value instanceof CharSequence s) {
            return s.isEmpty();
        }
        if (value instanceof Optional<?> o) {
            return o.isEmpty();
        }
        if (value instanceof Collection<?> c) {
            return c.isEmpty();
        }
        if (value instanceof Map<?, ?> m) {
            return m.isEmpty();
        }
        if (value.getClass().isArray()) {
            return Array.getLength(value) == 0;
        }
        return false;
    }
}