package org.simdjson.builder;

import org.simdjson.SimdjsonError;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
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
            sb.escapeAndAppendWithQuotes(e.name());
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
            sb.escapeAndAppendWithQuotes(String.valueOf(e.getKey()));
            sb.appendColon();
            writeValue(sb, e.getValue(), depth);
        }
        sb.endObject();
    }

    private static void writeBean(JsonStringBuilder sb, Object bean, int depth) {
        BeanPlan plan = beanPlan(bean.getClass());
        sb.startObject();
        boolean first = true;
        for (int i = 0; i < plan.keys.length; i++) {
            Object memberValue;
            try {
                memberValue = plan.readers[i].read(bean);
            } catch (Throwable e) {
                throw new IllegalArgumentException(
                        "Cannot read member '" + plan.keys[i] + "' of " + bean.getClass().getName(), e);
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

    // ------------------------------------------------------------------
    // Reflection plans (per type)
    // ------------------------------------------------------------------

    private record BeanPlan(String[] keys, Reader[] readers) {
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
        RecordComponent[] comps = type.getRecordComponents();
        if (comps != null && comps.length > 0) {
            // Record: serialize each non-ignored canonical component in declaration order.
            int n = 0;
            for (RecordComponent c : comps) {
                if (c.getAnnotation(JsonIgnore.class) == null) {
                    n++;
                }
            }
            String[] keys = new String[n];
            Reader[] readers = new Reader[n];
            int idx = 0;
            for (RecordComponent c : comps) {
                if (c.getAnnotation(JsonIgnore.class) != null) {
                    continue;
                }
                JsonName name = c.getAnnotation(JsonName.class);
                keys[idx] = name != null ? name.value() : c.getName();
                readers[idx] = componentAccessor(type, c);
                idx++;
            }
            return new BeanPlan(keys, readers);
        }

        // POJO: non-static, non-transient, non-ignored fields.
        Field[] fields = type.getDeclaredFields();
        int n = 0;
        for (Field f : fields) {
            if (!skip(f)) {
                n++;
            }
        }
        String[] keys = new String[n];
        Reader[] readers = new Reader[n];
        int idx = 0;
        MethodHandles.Lookup lookup = tryPrivateLookup(type);
        for (Field f : fields) {
            if (skip(f)) {
                continue;
            }
            JsonName name = f.getAnnotation(JsonName.class);
            keys[idx] = name != null ? name.value() : f.getName();
            readers[idx] = fieldReader(type, f, lookup);
            idx++;
        }
        return new BeanPlan(keys, readers);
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
    private static Reader componentAccessor(Class<?> type, RecordComponent c) {
        try {
            MethodHandles.Lookup lookup = tryPrivateLookup(type);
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
        return Modifier.isStatic(mod) || Modifier.isTransient(mod)
                || f.getAnnotation(JsonIgnore.class) != null;
    }
}