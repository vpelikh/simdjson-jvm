package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * A library of {@link Deserializer}s for common Java types and a deserializer for records and
 * plain POJOs.
 *
 * <p>This is the Java analogue of the C++ {@code simdjson::ondemand::std_deserialize} customization
 * points ({@code generic/ondemand/std_deserialize.h}), which support built-in types, string-like
 * types, STL containers, maps, optionals, smart pointers and (with static reflection) user-defined
 * structs. Because Java cannot use compile-time reflection like C++20 static reflection, the struct
 * deserializer here is built at runtime from a record's components or a POJO's fields.
 *
 * <p>To keep per-access costs low, the record constructor and POJO field setters are exposed
 * through cached {@link MethodHandle}s (created once per type from
 * {@link MethodHandles#privateLookupIn}) rather than paying per-access {@code java.lang.reflect}
 * {@code setAccessible}/{@code invoke} costs. JDK reflection is used only once during plan
 * construction to discover components and fields.
 *
 * <p>Example — a record deserialized directly by type:
 *
 * <pre>{@code
 * record Point(int x, int y) {}
 *
 * try (OnDemandParser parser = new OnDemandParser()) {
 *     OnDemandDocument doc = parser.iterate("{\"x\":3,\"y\":4}");
 *     Point p = doc.getObject().deserialize(StdDeserializer.forClass(Point.class));
 * }
 * }</pre>
 */
public final class StdDeserializer {

    private StdDeserializer() {
        // Static factory namespace.
    }

    // ------------------------------------------------------------------
    // Reflective accessor plans (cached MethodHandle accessors)
    // ------------------------------------------------------------------

    /** Per-type plans giving a cached constructor handle for records. */
    private static final ConcurrentMap<Class<?>, RecordPlan> RECORD_PLANS = new ConcurrentHashMap<>();

    /** Per-type plans giving a cached constructor handle and per-field setter handles for POJOs. */
    private static final ConcurrentMap<Class<?>, PojoPlan> POJO_PLANS = new ConcurrentHashMap<>();

    /**
     * Guards against genuinely self-referential record/POJO types during plan construction.
     * {@code ConcurrentHashMap.computeIfAbsent} cannot be used to build plans because nested
     * {@link #forType} calls for component/field types re-enter the same map and can hit the same
     * hash bin, throwing {@link IllegalStateException} "Recursive update" even for unrelated types.
     * Plans are therefore stored with {@code get}+{@code putIfAbsent}, and this per-thread set
     * detects true recursion (a type whose own plan is building) so an infinite loop throws a
     * clear error instead.
     */
    private static final ThreadLocal<java.util.HashSet<Class<?>>> PLAN_RECURSION_GUARD =
            ThreadLocal.withInitial(java.util.HashSet::new);

    /**
     * A precomputed, immutable plan for deserializing a record of type {@code type}.
     *
     * @param type the record type
     * @param ctor fast path: the canonical constructor as a handle, or {@code null} in reflection fallback
     * @param ctorRefl reflection fallback constructor (used only when {@code ctor} is {@code null})
     * @param selector the single-pass key selector built once for this record
     * @param componentDeserializers precomputed per-component deserializer, so the hot path skips
     *        {@code forType} dispatch
     * @param optional whether each component is an {@link Optional} (absent members are not an error)
     */
    private record RecordPlan(
            Class<?> type,
            MethodHandle ctor,
            Constructor<?> ctorRefl,
            KeySelector selector,
            Deserializer<?>[] componentDeserializers,
            boolean[] optional,
            boolean[] ignored,
            Object[] defaults) {
    }

    /**
     * A precomputed, immutable plan for one POJO field.
     *
     * @param key the field's JSON key
     * @param setter fast path: the field setter as a handle, or {@code null} in reflection fallback
     * @param field reflection fallback field (used only when {@code setter} is {@code null})
     * @param deserializer precomputed deserializer for this field's type, so the hot path skips
     *        {@code forType} dispatch
     */
    private record PojoFieldPlan(
            String key,
            MethodHandle setter,
            Field field,
            Deserializer<?> deserializer) {
    }

    /**
     * A precomputed, immutable plan for deserializing a POJO of type {@code type}.
     *
     * @param type the POJO type
     * @param ctor fast path: the no-arg constructor as a handle, or {@code null} in reflection fallback
     * @param ctorRefl reflection fallback constructor (used only when {@code ctor} is {@code null})
     * @param fields the per-field plans
     * @param selector the single-pass key selector built once for this POJO
     */
    private record PojoPlan(
            Class<?> type,
            MethodHandle ctor,
            Constructor<?> ctorRefl,
            PojoFieldPlan[] fields,
            KeySelector selector) {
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

    // ------------------------------------------------------------------
    // Built-in scalar types
    // ------------------------------------------------------------------

    /**
     * A {@code Deserializer} for an {@code int} (a range-checked 32-bit read).
     */
    public static Deserializer<Integer> forInteger() {
        return OnDemandValue::getInt32;
    }

    /**
     * A {@code Deserializer} for a {@code long}.
     */
    public static Deserializer<Long> forLong() {
        return OnDemandValue::getInt64;
    }

    /**
     * A {@code Deserializer} for a {@code byte} (a range-checked 8-bit read). Values that do not
     * fit yield {@link ErrorCode#NUMBER_OUT_OF_RANGE}, matching the C++ narrow-integer getters.
     */
    public static Deserializer<Byte> forByte() {
        return OnDemandValue::getInt8;
    }

    /**
     * A {@code Deserializer} for a {@code short} (a range-checked 16-bit read).
     */
    public static Deserializer<Short> forShort() {
        return OnDemandValue::getInt16;
    }

    /**
     * A {@code Deserializer} for a {@code float}.
     */
    public static Deserializer<Float> forFloat() {
        return OnDemandValue::getFloat;
    }

    /**
     * A {@code Deserializer} for a {@code double}.
     */
    public static Deserializer<Double> forDouble() {
        return OnDemandValue::getDouble;
    }

    /**
     * A {@code Deserializer} for a {@code boolean}.
     */
    public static Deserializer<Boolean> forBoolean() {
        return OnDemandValue::getBool;
    }

    /**
     * A {@code Deserializer} for a {@link String}.
     */
    public static Deserializer<String> forString() {
        return v -> v.getString(false);
    }

    /**
     * A {@code Deserializer} for a {@code char}, read from a single-character JSON string.
     *
     * <p>Mirrors the C++ {@code char} deserializer, which requires the string to be exactly one
     * character and returns {@link ErrorCode#INCORRECT_TYPE} otherwise.
     */
    public static Deserializer<Character> forChar() {
        return v -> {
            String str = v.getString(false);
            if (str.length() != 1) {
                throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
            }
            return str.charAt(0);
        };
    }

    /**
     * A {@code Deserializer} for an {@code Optional<T>}: a JSON {@code null} yields
     * {@link Optional#empty()}, anything else is deserialized with {@code inner}.
     *
     * <p>Mirrors the C++ {@code std::optional} deserializer.
     */
    public static <T> Deserializer<Optional<T>> forOptional(Deserializer<T> inner) {
        return v -> {
            if (v.isNull()) {
                return Optional.empty();
            }
            return Optional.of(inner.deserialize(v));
        };
    }

    // ------------------------------------------------------------------
    // Collections
    // ------------------------------------------------------------------

    /**
     * A {@code Deserializer} for a {@link List} of elements deserialized with {@code element}.
     *
     * <p>Mirrors the C++ {@code std::vector}/appendable-container deserializer: the value must be a
     * JSON array, each element is deserialized in order, and a failure on any element aborts the
     * whole result.
     */
    public static <E, C extends Collection<E>> Deserializer<C> forCollection(
            Deserializer<E> element, java.util.function.Supplier<C> factory) {
        return v -> {
            C out = factory.get();
            for (OnDemandValue e : v.getArray()) {
                out.add(element.deserialize(e));
            }
            return out;
        };
    }

    /**
     * A {@code Deserializer} for a {@link List} of elements deserialized with {@code element}.
     */
    public static <E> Deserializer<List<E>> forList(Deserializer<E> element) {
        return forCollection(element, ArrayList::new);
    }

    /**
     * A {@code Deserializer} for a {@link Set} of elements deserialized with {@code element}.
     */
    public static <E> Deserializer<Set<E>> forSet(Deserializer<E> element) {
        return forCollection(element, HashSet::new);
    }

    /**
     * A {@code Deserializer} for a {@link List} whose element type is deserialized with
     * {@link #forClass(Class)}.
     */
    public static <E> Deserializer<List<E>> forListOf(Class<E> elementType) {
        return forList(forClass(elementType));
    }

    /**
     * A {@code Deserializer} for a {@link Map} whose keys are JSON object keys (strings) and whose
     * values are deserialized with {@code valueDeserializer}.
     *
     * <p>Mirrors the C++ string-keyed-map deserializer ({@code std::map}/\texttt{std::unordered_map}).
     */
    public static <V> Deserializer<Map<String, V>> forMap(Deserializer<V> valueDeserializer) {
        return forMapOf(LinkedHashMap::new, valueDeserializer);
    }

    /**
     * A {@code Deserializer} for a {@link Map} with the given factory, whose values are deserialized
     * with {@code valueDeserializer}.
     */
    public static <V, M extends Map<String, V>> Deserializer<M> forMapOf(
            java.util.function.Supplier<M> factory, Deserializer<V> valueDeserializer) {
        return v -> {
            M out = factory.get();
            for (OnDemandField field : v.getObject()) {
                out.put(field.unescapedKey(), valueDeserializer.deserialize(field.value()));
            }
            return out;
        };
    }

    /**
     * A {@code Deserializer} for a {@link Map} whose values are deserialized with
     * {@link #forClass(Class)}.
     */
    public static <V> Deserializer<Map<String, V>> forMapOf(Class<V> valueType) {
        return forMap(forClass(valueType));
    }

    // ------------------------------------------------------------------
    // Enums
    // ------------------------------------------------------------------

    /**
     * A {@code Deserializer} for an enum from its JSON string name, mirroring the C++ enumerator
     * reflection path. Matching is exact (case-sensitive). Returns
     * {@link ErrorCode#INCORRECT_TYPE} when the string does not match any constant.
     *
     * @param enumType the enum class
     */
    public static <E extends Enum<E>> Deserializer<E> forEnum(Class<E> enumType) {
        return v -> {
            String name = v.getString(false);
            for (E constant : enumType.getEnumConstants()) {
                if (constant.name().equals(name)) {
                    return constant;
                }
            }
            throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
        };
    }

    // ------------------------------------------------------------------
    // Records and POJOs
    // ------------------------------------------------------------------

    /**
     * A reflection-based {@code Deserializer} for a Java record or POJO.
     *
     * <p>For a record, each component is matched by its name (or an {@link JsonName} override). For
     * a POJO, each non-static, non-transient field is matched by its name (or {@link JsonName}).
     * Component/field types are deserialized with {@link #forType} and may be any of the
     * supported types, or another record/POJO handled by recursion.
     *
     * <p>The deserializer walks the object once with a {@link KeySelector} built from the component
     * names (the Java analogue of the C++ {@code key_selector} single-pass path).
     *
     * @param type the record or POJO class; note that records with a non-canonical constructor, or
     *        POJOs without a no-arg constructor, are not supported
     * @throws IllegalArgumentException if the class is not a record or a POJO with a no-arg
     *         constructor
     */
    public static <T> Deserializer<T> forClass(Class<T> type) {
        if (type.isRecord()) {
            return record(type);
        }
        if (type.isEnum()) {
            @SuppressWarnings("unchecked")
            Deserializer<T> enumDes = (Deserializer<T>) forEnum(type.asSubclass(Enum.class));
            return enumDes;
        }
        return pojo(type);
    }

    private static <T> Deserializer<T> record(Class<T> type) {
        RecordPlan plan = recordPlan(type);
        return v -> deserializeRecord(v, plan, plan.selector());
    }

    /** Reentrancy-safe access to the record-plan cache (see {@link #PLAN_RECURSION_GUARD}). */
    private static RecordPlan recordPlan(Class<?> type) {
        RecordPlan existing = RECORD_PLANS.get(type);
        if (existing != null) {
            return existing;
        }
        java.util.HashSet<Class<?>> active = PLAN_RECURSION_GUARD.get();
        if (!active.add(type)) {
            throw new IllegalArgumentException(
                    "Recursive (self-referential) record type cannot be deserialized: " + type.getName());
        }
        try {
            RecordPlan built = buildRecordPlan(type);
            RecordPlan raced = RECORD_PLANS.putIfAbsent(type, built);
            return raced != null ? raced : built;
        } finally {
            active.remove(type);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> RecordPlan buildRecordPlan(Class<T> type) {
        RecordComponent[] components = type.getRecordComponents();
        Class<?>[] paramTypes = new Class<?>[components.length];
        String[] keys = new String[components.length];
        Deserializer<?>[] deserializers = new Deserializer<?>[components.length];
        boolean[] optional = new boolean[components.length];
        boolean[] ignored = new boolean[components.length];
        Object[] defaults = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            Class<?> paramType = component.getType();
            paramTypes[i] = paramType;
            JsonName ann = component.getAnnotation(JsonName.class);
            keys[i] = ann != null ? ann.value() : component.getName();
            java.lang.reflect.Type generic = component.getGenericType();
            deserializers[i] = forType(generic);
            optional[i] = isOptional(generic);
            if (component.getAnnotation(JsonIgnore.class) != null) {
                ignored[i] = true;
                defaults[i] = defaultFor(paramType, optional[i]);
            }
        }
        Constructor<T> canonical;
        try {
            canonical = type.getDeclaredConstructor(paramTypes);
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(
                    "Record has no canonical constructor: " + type.getName(), e);
        }
        MethodHandle ctor = null;
        MethodHandles.Lookup lookup = tryPrivateLookup(type);
        if (lookup != null) {
            try {
                // Pre-spread the constructor to accept an Object[] directly, avoiding the slow
                // invokeWithArguments path (which builds a List per call) on every deserialization.
                ctor = lookup.unreflectConstructor(canonical)
                        .asSpreader(Object[].class, canonical.getParameterCount());
            } catch (IllegalAccessException e) {
                ctor = null;
            }
        }
        if (ctor == null) {
            // Fall back to reflective access (type's module not readable by this module).
            try {
                canonical.setAccessible(true);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(
                        "Cannot access canonical constructor of " + type.getName(), e);
            }
        }
        return new RecordPlan(type, ctor, ctor == null ? canonical : null,
                new KeySelector(keys), deserializers, optional, ignored, defaults);
    }

    /** The value to use for an {@link JsonIgnore}d component: a zero for primitives, else {@code null}
     *  (or {@link Optional#empty()} when the component is optional). */
    private static Object defaultFor(Class<?> type, boolean isOptional) {
        if (isOptional) {
            return Optional.empty();
        }
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == char.class) {
            return '\u0000';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        return 0d; // double
    }

    @SuppressWarnings("unchecked")
    private static <T> T deserializeRecord(
            OnDemandValue value, RecordPlan plan, KeySelector selector) {
        int n = plan.componentDeserializers().length;
        Object[] args = new Object[n];
        boolean[] seen = new boolean[n];

        ErrorCode walk = value.getObject().forEach(selector, (index, fieldValue) -> {
            seen[index] = true;
            args[index] = plan.componentDeserializers()[index].deserialize(fieldValue);
            return ErrorCode.SUCCESS;
        });
        if (walk != ErrorCode.SUCCESS) {
            throw new SimdjsonError(walk);
        }
        for (int i = 0; i < n; i++) {
            if (plan.ignored()[i]) {
                // @JsonIgnore component: never required, always the type default.
                args[i] = plan.defaults()[i];
                continue;
            }
            if (!plan.optional()[i] && !seen[i]) {
                throw new SimdjsonError(ErrorCode.NO_SUCH_FIELD);
            }
            if (plan.optional()[i] && !seen[i]) {
                args[i] = Optional.empty();
            }
        }
        try {
            Object constructed;
            if (plan.ctor() != null) {
                constructed = plan.ctor().invoke(args);
            } else {
                constructed = plan.ctorRefl().newInstance(args);
            }
            return (T) constructed;
        } catch (Throwable e) {
            throw new IllegalArgumentException(
                    "Failed to construct " + plan.type().getName() + " during deserialization", e);
        }
    }

    private static <T> Deserializer<T> pojo(Class<T> type) {
        PojoPlan plan = pojoPlan(type);
        return v -> deserializePojo(v, plan);
    }

    /** Reentrancy-safe access to the POJO-plan cache (see {@link #PLAN_RECURSION_GUARD}). */
    private static PojoPlan pojoPlan(Class<?> type) {
        PojoPlan existing = POJO_PLANS.get(type);
        if (existing != null) {
            return existing;
        }
        java.util.HashSet<Class<?>> active = PLAN_RECURSION_GUARD.get();
        if (!active.add(type)) {
            throw new IllegalArgumentException(
                    "Recursive (self-referential) POJO type cannot be deserialized: " + type.getName());
        }
        try {
            PojoPlan built = buildPojoPlan(type);
            PojoPlan raced = POJO_PLANS.putIfAbsent(type, built);
            return raced != null ? raced : built;
        } finally {
            active.remove(type);
        }
    }

    private static String[] toKeys(PojoFieldPlan[] fields) {
        String[] keys = new String[fields.length];
        for (int i = 0; i < fields.length; i++) {
            keys[i] = fields[i].key;
        }
        return keys;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> PojoPlan buildPojoPlan(Class<T> type) {
        // Discover eligible fields (non-static, non-transient) using JDK reflection once.
        List<Field> fields = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                int mod = f.getModifiers();
                if (Modifier.isStatic(mod) || Modifier.isTransient(mod)
                        || f.getAnnotation(JsonIgnore.class) != null) {
                    continue;
                }
                fields.add(f);
            }
        }
        Constructor<T> ctor;
        try {
            ctor = type.getDeclaredConstructor();
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(
                    "POJO must have a no-arg constructor: " + type.getName(), e);
        }
        MethodHandles.Lookup lookup = tryPrivateLookup(type);
        MethodHandle ctorHandle = null;
        if (lookup != null) {
            try {
                ctorHandle = lookup.unreflectConstructor(ctor);
            } catch (IllegalAccessException e) {
                ctorHandle = null;
            }
        }
        if (ctorHandle == null) {
            try {
                ctor.setAccessible(true);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(
                        "Cannot access constructor of " + type.getName(), e);
            }
        }
        PojoFieldPlan[] plans = new PojoFieldPlan[fields.size()];
        for (int i = 0; i < fields.size(); i++) {
            Field f = fields.get(i);
            JsonName ann = f.getAnnotation(JsonName.class);
            String key = ann != null ? ann.value() : f.getName();
            MethodHandle setter = null;
            if (lookup != null) {
                try {
                    setter = lookup.unreflectSetter(f);
                } catch (IllegalAccessException e) {
                    setter = null;
                }
            }
            if (setter == null) {
                try {
                    f.setAccessible(true);
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException(
                            "Cannot access field " + f.getDeclaringClass().getName() + "." + f.getName(), e);
                }
            }
            java.lang.reflect.Type genericType = f.getGenericType();
            plans[i] = new PojoFieldPlan(key, setter, setter == null ? f : null, forType(genericType));
        }
        KeySelector selector = new KeySelector(toKeys(plans));
        return new PojoPlan(type, ctorHandle, ctorHandle == null ? ctor : null, plans, selector);
    }

    @SuppressWarnings("unchecked")
    private static <T> T deserializePojo(
            OnDemandValue value, PojoPlan plan) {
        Object out;
        try {
            if (plan.ctor() != null) {
                out = plan.ctor().invoke();
            } else {
                out = plan.ctorRefl().newInstance();
            }
        } catch (Throwable e) {
            throw new IllegalArgumentException(
                    "Failed to construct " + plan.type().getName() + " during deserialization", e);
        }
        PojoFieldPlan[] fieldPlans = plan.fields();
        boolean[] seen = new boolean[fieldPlans.length];

        ErrorCode walk = value.getObject().forEach(plan.selector(), (index, fieldValue) -> {
            PojoFieldPlan p = fieldPlans[index];
            seen[index] = true;
            Object parsed = p.deserializer().deserialize(fieldValue);
            try {
                if (p.setter() != null) {
                    p.setter().invoke(out, parsed);
                } else {
                    p.field().set(out, parsed);
                }
            } catch (Throwable ex) {
                throw new IllegalArgumentException(
                        "Failed to set " + plan.type().getName() + "." + p.key(), ex);
            }
            return ErrorCode.SUCCESS;
        });
        if (walk != ErrorCode.SUCCESS) {
            throw new SimdjsonError(walk);
        }
        // POJO fields are mutable and default-initialized, so missing fields are not an error
        // (matching the C++ behavior of leaving a member at its default when absent).
        return (T) out;
    }

    // ------------------------------------------------------------------
    // Type dispatch
    // ------------------------------------------------------------------

    /**
     * A {@code Deserializer} for the given type, using reflection to find a matching
     * {@link StdDeserializer}. This is the entry point used to deserialize record/POJO components.
     *
     * @param type the (possibly generic) type to deserialize
     * @throws IllegalArgumentException if no deserializer is known for the type
     */
    public static Deserializer<?> forType(java.lang.reflect.Type type) {
        if (type instanceof Class<?> c) {
            return resolveClass(c);
        }
        if (type instanceof java.lang.reflect.ParameterizedType pt) {
            java.lang.reflect.Type raw = pt.getRawType();
            if (raw == List.class || raw == java.util.Collection.class) {
                return forList(forType(pt.getActualTypeArguments()[0]));
            }
            if (raw == Set.class) {
                return forSet(forType(pt.getActualTypeArguments()[0]));
            }
            if (raw == Map.class) {
                return forMap(forType(pt.getActualTypeArguments()[1]));
            }
            if (raw == Optional.class) {
                return forOptional(forType(pt.getActualTypeArguments()[0]));
            }
            if (raw instanceof Class<?> rc) {
                return resolveClass(rc);
            }
        }
        throw new IllegalArgumentException("No StdDeserializer for type: " + type.getTypeName());
    }

    private static Deserializer<?> resolveClass(Class<?> type) {
        if (type.isRecord()) {
            return record(type);
        }
        if (type.isEnum()) {
            return forEnum(type.asSubclass(Enum.class));
        }
        if (type == int.class || type == Integer.class) {
            return forInteger();
        }
        if (type == long.class || type == Long.class) {
            return forLong();
        }
        if (type == byte.class || type == Byte.class) {
            return forByte();
        }
        if (type == short.class || type == Short.class) {
            return forShort();
        }
        if (type == float.class || type == Float.class) {
            return forFloat();
        }
        if (type == double.class || type == Double.class) {
            return forDouble();
        }
        if (type == boolean.class || type == Boolean.class) {
            return forBoolean();
        }
        if (type == String.class) {
            return forString();
        }
        if (type == char.class || type == Character.class) {
            return forChar();
        }
        if (type == List.class) {
            throw new IllegalArgumentException(
                    "List needs a component deserializer; use forList(element) explicitly");
        }
        if (type == Set.class) {
            throw new IllegalArgumentException(
                    "Set needs a component deserializer; use forSet(element) explicitly");
        }
        if (type == Map.class) {
            throw new IllegalArgumentException(
                    "Map needs a value deserializer; use forMap(value) explicitly");
        }
        if (type == Optional.class) {
            throw new IllegalArgumentException(
                    "Optional type needs a component deserializer; use forOptional(inner) explicitly");
        }
        // Any other concrete class is treated as a POJO (a MethodHandle-based plan). This includes
        // POJOs nested as record components or inside containers; interfaces and abstract classes
        // fail in buildPojoPlan with a clear message.
        if (!type.isInterface() && !Modifier.isAbstract(type.getModifiers())) {
            return pojo(type);
        }
        throw new IllegalArgumentException("No StdDeserializer for type: " + type.getName());
    }

    private static boolean isOptional(java.lang.reflect.Type type) {
        if (type instanceof Class<?> c) {
            return c == Optional.class;
        }
        if (type instanceof java.lang.reflect.ParameterizedType pt) {
            return pt.getRawType() == Optional.class;
        }
        return false;
    }
}