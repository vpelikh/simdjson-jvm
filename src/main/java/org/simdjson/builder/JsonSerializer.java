package org.simdjson.builder;

import org.simdjson.SimdjsonError;
import org.simdjson.annotation.Annotations;
import org.simdjson.annotation.JsonFlatten;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonInclude;
import org.simdjson.annotation.JsonName;
import org.simdjson.annotation.JsonTransparent;
import org.simdjson.internal.Concepts;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reflection-based serializer that writes a Java object to a JSON string.
 *
 * <p>Mirrors the object-to-JSON direction of the C++ {@code simdjson::builder}
 * (the {@code atom} dispatch in {@code generic/builder/json_builder.h}),
 * adapted to Java runtime reflection (the accepted analog of C++26 static
 * reflection, as documented in issue #6).
 *
 * <p>Supported value kinds (the Java analogue of the C++ {@code atom} overloads):
 * <ul>
 *   <li>primitives and boxed primitives &rarr; JSON numbers;</li>
 *   <li>{@code char}/{@link Character}, {@link String}, {@link Enum} and
 *       {@link CharSequence} &rarr; quoted strings;</li>
 *   <li>{@code null} and {@link Optional#empty()} &rarr; {@code null};</li>
 *   <li>records and POJO beans &rarr; {@code {"fieldName":value,...}} (reflected
 *       members, honoring {@link JsonName} and {@link JsonIgnore});</li>
 *   <li>{@link Iterable}, arrays and {@link Map} &rarr; JSON arrays / objects.</li>
 * </ul>
 *
 * <p>Records are reflected via their canonical accessors; POJOs via non-static,
 * non-{@code transient} fields. Plans are cached per type. Nested serialization is
 * depth-limited to bound recursion on cyclic structures.
 */
public final class JsonSerializer {

    /** Maximum nesting depth to guard against cyclic object graphs. */
    private static final int MAX_DEPTH = 100;

    private JsonSerializer() {
    }

    /**
     * Serialize an object to a JSON string.
     *
     * @param obj the object to serialize
     * @return the JSON text
     * @throws SimdjsonError          if the nesting depth limit is exceeded
     * @throws IllegalArgumentException if an unsupported or unreadable type is encountered
     */
    public static String toJson(Object obj) {
        JsonStringBuilder sb = new JsonStringBuilder();
        writeValue(sb, obj, MAX_DEPTH);
        return sb.toString();
    }

    /**
     * Serialize an object into an existing {@link JsonStringBuilder}.
     *
     * @param sb  the target builder
     * @param obj the object to serialize
     */
    public static void toJson(JsonStringBuilder sb, Object obj) {
        writeValue(sb, obj, MAX_DEPTH);
    }

    // ------------------------------------------------------------------
    // Value dispatch (the Java analogue of C++ atom())
    // ------------------------------------------------------------------

    private static void writeValue(JsonStringBuilder sb, Object value, int depth) {
        if (value == null) {
            sb.appendNull();
            return;
        }
        if (depth <= 0) {
            throw new SimdjsonError(org.simdjson.ErrorCode.TAPE_ERROR);
        }
        if (value instanceof Optional<?> opt) {
            writeValue(sb, opt.orElse(null), depth - 1);
            return;
        }
        if (value instanceof Enum<?> e) {
            // Honor the enumeration's @JsonNaming / @JsonName, matching the deserializer's keys.
            @SuppressWarnings({"unchecked", "rawtypes"})
            String key = Annotations.enumKey((Class) e.getDeclaringClass(), e);
            sb.escapeAndAppendWithQuotes(key);
            return;
        }
        Class<?> c = value.getClass();
        if (value instanceof String) {
            sb.escapeAndAppendWithQuotes((String) value);
        } else if (value instanceof Character) {
            sb.escapeAndAppendWithQuotes((char) value);
        } else if (value instanceof Boolean) {
            sb.append((Boolean) value);
        } else if (value instanceof Integer || value instanceof Long
                || value instanceof Short || value instanceof Byte) {
            sb.append(((Number) value).longValue());
        } else if (value instanceof Float || value instanceof Double) {
            sb.append(((Number) value).doubleValue());
        } else if (value instanceof CharSequence) {
            sb.escapeAndAppendWithQuotes(value.toString());
        } else if (c.isArray()) {
            writeArray(sb, value, depth - 1);
        } else if (value instanceof Iterable<?> it) {
            writeIterable(sb, it, depth - 1);
        } else if (value instanceof Map<?, ?> m) {
            writeMap(sb, m, depth - 1);
        } else if (Concepts.isPair(value.getClass()) && value instanceof Map.Entry<?, ?> entry) {
            // The Java analogue of the C++ is_pair concept: a map entry is a key/value object.
            sb.startObject();
            sb.escapeAndAppendWithQuotes("key");
            sb.appendColon();
            writeValue(sb, entry.getKey(), depth - 1);
            sb.appendComma();
            sb.escapeAndAppendWithQuotes("value");
            sb.appendColon();
            writeValue(sb, entry.getValue(), depth - 1);
            sb.endObject();
        } else if (value instanceof Number) {
            // BigInteger, BigDecimal, AtomicInteger, etc.
            sb.append(String.valueOf(value));
        } else {
            writeBean(sb, value, depth - 1);
        }
    }

    private static void writeArray(JsonStringBuilder sb, Object array, int depth) {
        sb.startArray();
        int len = Array.getLength(array);
        for (int i = 0; i < len; i++) {
            if (i > 0) {
                sb.appendComma();
            }
            writeValue(sb, Array.get(array, i), depth);
        }
        sb.endArray();
    }

    private static void writeIterable(JsonStringBuilder sb, Iterable<?> it, int depth) {
        sb.startArray();
        boolean first = true;
        for (Object item : it) {
            if (!first) {
                sb.appendComma();
            }
            first = false;
            writeValue(sb, item, depth);
        }
        sb.endArray();
    }

    private static void writeMap(JsonStringBuilder sb, Map<?, ?> map, int depth) {
        sb.startObject();
        boolean first = true;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (!first) {
                sb.appendComma();
            }
            first = false;
            sb.escapeAndAppendWithQuotes(mapKey(e.getKey()));
            sb.appendColon();
            writeValue(sb, e.getValue(), depth);
        }
        sb.endObject();
    }

    /** The JSON key for a map entry: enum keys honor {@link JsonName}/{@link JsonNaming}. */
    private static String mapKey(Object key) {
        if (key instanceof Enum<?> e) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            String named = Annotations.enumKey((Class) e.getDeclaringClass(), e);
            return named;
        }
        return String.valueOf(key);
    }

    private static void writeBean(JsonStringBuilder sb, Object bean, int depth) {
        BeanPlan plan = beanPlan(bean.getClass());
        if (plan.transparent() >= 0) {
            writeValue(sb, readMember(plan, plan.transparent(), bean), depth);
            return;
        }
        sb.startObject();
        boolean first = true;
        for (int i = 0; i < plan.keys.length; i++) {
            if (plan.flatten()[i]) {
                // Inline the nested object's members: write its fields directly here.
                first = writeFlattened(sb, plan, i, bean, depth, first);
                continue;
            }
            Object memberValue = readMember(plan, i, bean);
            if (!Annotations.include(plan.includes()[i], memberValue)) {
                continue;
            }
            if (!first) {
                sb.appendComma();
            }
            first = false;
            sb.escapeAndAppendWithQuotes(plan.keys[i]);
            sb.appendColon();
            writeValue(sb, memberValue, depth);
        }
        sb.endObject();
    }

    private static Object readMember(BeanPlan plan, int i, Object bean) {
        try {
            return plan.readers[i].read(bean);
        } catch (Throwable e) {
            throw new IllegalArgumentException(
                    "Cannot read member '" + plan.keys[i] + "' of " + bean.getClass().getName(), e);
        }
    }

    /**
     * Write a {@link JsonFlatten} member's own members inline, returning the updated
     * {@code first} flag.
     */
    private static boolean writeFlattened(
            JsonStringBuilder sb, BeanPlan plan, int i, Object bean, int depth, boolean first) {
        if (depth <= 0) {
            // Guard against a cyclic @JsonFlatten chain (the flattened recursion would not otherwise
            // terminate); mirrors the depth limit used for plain nested values.
            throw new SimdjsonError(org.simdjson.ErrorCode.TAPE_ERROR);
        }
        Object nested = readMember(plan, i, bean);
        if (nested == null) {
            return first;
        }
        BeanPlan child = beanPlan(nested.getClass());
        if (child.transparent() >= 0) {
            if (!first) {
                sb.appendComma();
            }
            sb.escapeAndAppendWithQuotes(plan.keys[i]);
            sb.appendColon();
            writeValue(sb, readMember(child, child.transparent(), nested), depth);
            return false;
        }
        for (int j = 0; j < child.keys.length; j++) {
            if (child.flatten()[j]) {
                first = writeFlattened(sb, child, j, nested, depth - 1, first);
                continue;
            }
            Object childValue = readMember(child, j, nested);
            if (!Annotations.include(child.includes()[j], childValue)) {
                continue;
            }
            if (!first) {
                sb.appendComma();
            }
            first = false;
            sb.escapeAndAppendWithQuotes(child.keys[j]);
            sb.appendColon();
            writeValue(sb, childValue, depth);
        }
        return first;
    }

    // ------------------------------------------------------------------
    // Reflection plans (per type)
    // ------------------------------------------------------------------

    /**
     * A per-type serialization plan.
     *
     * @param keys the JSON key for each member (in declaration order)
     * @param readers the accessor for each member
     * @param includes the {@link JsonInclude} policy for each member ({@code null} is {@code ALWAYS})
     * @param flatten whether each member is a {@link JsonFlatten} member
     * @param transparent the index of the single member of a {@link JsonTransparent} type, else -1
     */
    private record BeanPlan(
            String[] keys,
            Reader[] readers,
            JsonInclude[] includes,
            boolean[] flatten,
            int transparent) {
    }

    /** A serializable member, used only while validating flatten key collisions. */
    private record MemberKeys(String key, boolean flatten, Class<?> type) {
    }

    /**
     * Fast accessor for one serializable member: a {@link MethodHandle} (record accessor or POJO
     * field getter) or a {@link VarHandle} (POJO field), captured once per type. Reads throw
     * {@link IllegalArgumentException} on failure.
     */
    @FunctionalInterface
    private interface Reader {
        Object read(Object bean) throws Throwable;
    }

    /** Wraps a {@link MethodHandle} as a {@link Reader}. */
    private record HandleReader(MethodHandle handle) implements Reader {
        @Override
        public Object read(Object bean) throws Throwable {
            return handle.invoke(bean);
        }
    }

    /** Wraps a {@link VarHandle} (wrapped as a static getter handle) as a {@link Reader}. */
    private record VarHandleReader(VarHandle varHandle) implements Reader {
        @Override
        public Object read(Object bean) throws Throwable {
            return varHandle.get(bean);
        }
    }

    private static final Map<Class<?>, BeanPlan> PLAN_CACHE = new ConcurrentHashMap<>();

    private static BeanPlan beanPlan(Class<?> type) {
        BeanPlan cached = PLAN_CACHE.get(type);
        if (cached != null) {
            return cached;
        }
        BeanPlan built = buildBeanPlan(type);
        BeanPlan raced = PLAN_CACHE.putIfAbsent(type, built);
        return raced != null ? raced : built;
    }

    private static BeanPlan buildBeanPlan(Class<?> type) {
        MethodHandles.Lookup lookup = tryPrivateLookup(type);
        List<String> keys = new ArrayList<>();
        List<Reader> readers = new ArrayList<>();
        List<JsonInclude> includes = new ArrayList<>();
        List<Boolean> flatten = new ArrayList<>();
        int transparent = -1;

        if (type.isRecord()) {
            for (RecordComponent c : type.getRecordComponents()) {
                JsonIgnore ignore = c.getAnnotation(JsonIgnore.class);
                if (Annotations.skip(ignore, true)) {
                    continue;
                }
                JsonName name = c.getAnnotation(JsonName.class);
                keys.add(Annotations.jsonKey(type, c.getName(), name));
                readers.add(componentAccessor(type, c, lookup));
                includes.add(c.getAnnotation(JsonInclude.class));
                boolean isFlatten = c.getAnnotation(JsonFlatten.class) != null;
                if (isFlatten) {
                    requireFlattenable(type, c.getName(), c.getType());
                }
                flatten.add(isFlatten);
            }
            transparent = transparentIndex(type, keys.size());
        } else {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (skip(f)) {
                        continue;
                    }
                    JsonName name = f.getAnnotation(JsonName.class);
                    keys.add(Annotations.jsonKey(type, f.getName(), name));
                    readers.add(fieldReader(type, f, lookup));
                    includes.add(f.getAnnotation(JsonInclude.class));
                    boolean isFlatten = f.getAnnotation(JsonFlatten.class) != null;
                    if (isFlatten) {
                        requireFlattenable(type, f.getName(), f.getType());
                    }
                    flatten.add(isFlatten);
                }
            }
            transparent = transparentIndex(type, keys.size());
        }

        if (transparent >= 0) {
            // Keep only the transparent member.
            List<String> tKeys = new ArrayList<>();
            tKeys.add(keys.get(transparent));
            List<Reader> tReaders = new ArrayList<>();
            tReaders.add(readers.get(transparent));
            List<JsonInclude> tIncludes = new ArrayList<>();
            tIncludes.add(includes.get(transparent));
            List<Boolean> tFlatten = new ArrayList<>();
            tFlatten.add(false);
            keys = tKeys;
            readers = tReaders;
            includes = tIncludes;
            flatten = tFlatten;
            transparent = 0;
        }

        checkNoCollidingKeys(type);
        return new BeanPlan(keys.toArray(new String[0]), readers.toArray(new Reader[0]),
                includes.toArray(new JsonInclude[0]), toBooleanArray(flatten), transparent);
    }

    /**
     * Reject a type whose serialized output would contain the same JSON key twice. A {@link JsonFlatten}
     * member inlines its own members into the enclosing object, so a collision can span the flatten
     * boundary (for example a member {@code x} beside a flattened member that also declares {@code x}).
     * The deserializer rejects such a plan at build time; without this check the serializer would
     * silently emit a duplicate key.
     */
    private static void checkNoCollidingKeys(Class<?> type) {
        java.util.Set<String> emitted = new java.util.HashSet<>();
        collectKeys(type, type, emitted, new java.util.HashSet<>());
    }

    /**
     * Collect the JSON keys {@code type} emits (recursing into a flattened member's own members) and
     * throw when a key repeats. This walks the type descriptors directly (rather than the cached
     * plans) so a mutual flatten between two types cannot recurse through plan construction; the
     * {@code active} set stops the walk on a flatten cycle (already reported by the write-time depth
     * guard).
     *
     * @param root the enclosing type the check started from (named in the error message)
     * @param type the type whose members are being walked
     * @param emitted the JSON keys emitted so far, across the whole flatten tree
     * @param active the flatten types on the current path (guards against a flatten cycle)
     */
    private static void collectKeys(Class<?> root, Class<?> type, java.util.Set<String> emitted,
            java.util.Set<Class<?>> active) {
        if (!active.add(type)) {
            return;
        }
        try {
            for (MemberKeys m : memberKeys(type)) {
                if (m.flatten()) {
                    collectKeys(root, m.type(), emitted, active);
                } else if (!emitted.add(m.key())) {
                    throw new IllegalArgumentException("Duplicate JSON key \"" + m.key()
                            + "\" in " + root.getName()
                            + " (two members, possibly through a flattened member, share this key)");
                }
            }
        } finally {
            active.remove(type);
        }
    }

    /** The serializable members of {@code type} (filtered by {@link JsonIgnore}), in declaration order. */
    private static List<MemberKeys> memberKeys(Class<?> type) {
        List<MemberKeys> out = new ArrayList<>();
        if (type.isRecord()) {
            for (RecordComponent c : type.getRecordComponents()) {
                if (Annotations.skip(c.getAnnotation(JsonIgnore.class), true)) {
                    continue;
                }
                JsonName name = c.getAnnotation(JsonName.class);
                out.add(new MemberKeys(Annotations.jsonKey(type, c.getName(), name),
                        c.getAnnotation(JsonFlatten.class) != null, c.getType()));
            }
        } else {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (skip(f)) {
                        continue;
                    }
                    JsonName name = f.getAnnotation(JsonName.class);
                    out.add(new MemberKeys(Annotations.jsonKey(type, f.getName(), name),
                            f.getAnnotation(JsonFlatten.class) != null, f.getType()));
                }
            }
        }
        return out;
    }

    /**
     * Reject a {@link JsonFlatten} member whose type is not an aggregate, matching the deserializer's
     * check so a bad annotation fails clearly at plan build rather than while reflecting JDK internals.
     */
    private static void requireFlattenable(Class<?> type, String member, Class<?> memberType) {
        if (!org.simdjson.ondemand.StdDeserializer.isFlattenableAggregate(memberType)) {
            throw new IllegalArgumentException("@JsonFlatten member " + type.getName() + "." + member
                    + " must be a record or concrete POJO type");
        }
        if (memberType.isAnnotationPresent(JsonTransparent.class)) {
            // A transparent type has no member keys to inline: flattening it is ambiguous.
            throw new IllegalArgumentException("@JsonFlatten member " + type.getName() + "." + member
                    + " must not be a @JsonTransparent type");
        }
    }

    private static int transparentIndex(Class<?> type, int emittedCount) {
        if (!type.isAnnotationPresent(JsonTransparent.class)) {
            return -1;
        }
        if (emittedCount != 1) {
            throw new IllegalArgumentException("@JsonTransparent type " + type.getName()
                    + " requires exactly one non-ignored member, found " + emittedCount);
        }
        return 0;
    }

    private static boolean[] toBooleanArray(List<Boolean> values) {
        boolean[] out = new boolean[values.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = values.get(i);
        }
        return out;
    }

    /** A lookup able to reach private members of {@code type}, or {@code null} if the type's
     *  module is not readable by this module (callers then fall back to reflection). */
    private static MethodHandles.Lookup tryPrivateLookup(Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(type, MethodHandles.lookup());
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    /** Build a fast accessor (MethodHandle) for a record component's canonical accessor. */
    private static Reader componentAccessor(Class<?> type, RecordComponent c, MethodHandles.Lookup lookup) {
        try {
            if (lookup != null) {
                return new HandleReader(lookup.unreflect(c.getAccessor()));
            }
            // Reflection fallback for a closed module.
            java.lang.reflect.Method acc = c.getAccessor();
            acc.setAccessible(true);
            return new HandleReader(MethodHandles.lookup().unreflect(acc));
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "Cannot access record component '" + c.getName() + "' of " + type.getName(), e);
        }
    }

    /** Build a {@link Reader} for a POJO field: VarHandle (fastest) then MethodHandle, else reflection. */
    private static Reader fieldReader(Class<?> type, Field f, MethodHandles.Lookup lookup) {
        if (lookup != null) {
            try {
                // Prefer a VarHandle: the JVM compiles get() to a single load, no per-call adapter.
                VarHandle vh = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                        .findVarHandle(type, f.getName(), f.getType());
                return new VarHandleReader(vh);
            } catch (Exception e) {
                // fall through to MethodHandle
            }
            try {
                MethodHandle getter = lookup.unreflectGetter(f);
                return new HandleReader(getter);
            } catch (Exception e) {
                // fall through to reflection
            }
        }
        // Reflection fallback for closed modules.
        try {
            f.setAccessible(true);
            return new ReflectionReader(f);
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "Cannot access field '" + f.getName() + "' of " + type.getName(), e);
        }
    }

    /** Reflection fallback reader (used when the type's module is not readable). */
    private record ReflectionReader(Field field) implements Reader {
        @Override
        public Object read(Object bean) throws Throwable {
            return field.get(bean);
        }
    }

    private static boolean skip(Field f) {
        int mod = f.getModifiers();
        // Honor the serialization direction of @JsonIgnore, exactly like the record path: a member
        // marked @JsonIgnore(serialize = false) is kept (it is only skipped when deserializing).
        return Modifier.isStatic(mod) || Modifier.isTransient(mod)
                || Annotations.skip(f.getAnnotation(JsonIgnore.class), true);
    }
}