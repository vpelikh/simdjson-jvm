package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.annotation.Annotations;
import org.simdjson.annotation.JsonAlias;
import org.simdjson.annotation.JsonDefaultValue;
import org.simdjson.annotation.JsonDenyUnknownFields;
import org.simdjson.annotation.JsonFlatten;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;
import org.simdjson.annotation.JsonTransparent;
import org.simdjson.internal.Concepts;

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
 * <p>The reflective plan honors the {@code org.simdjson.annotation} binding annotations (the Java
 * analogue of the C++ {@code annotations.h} static-reflection annotations, issue #6): {@code
 * JsonName}/{@code JsonAlias} key selection, {@code JsonNaming} rename-all, {@code JsonDefaultValue}
 * optional members, {@code JsonDenyUnknownFields} strict mode, {@code JsonTransparent} single-member
 * types, {@code JsonFlatten} inlined members and the one-way {@code JsonIgnore} skips.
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
        // Resolve the accepted JSON keys once: an explicit @JsonName on the constant wins, then the
        // enumeration's @JsonNaming convention, then the Java constant name (the Java analogue of
        // json_key_name/json_key_names in the C++ annotations.h). @JsonAlias adds extra keys.
        ConcurrentMap<String, E> byKey = new ConcurrentHashMap<>();
        for (E constant : enumType.getEnumConstants()) {
            JsonName rename;
            JsonAlias alias;
            try {
                java.lang.reflect.Field f = enumType.getField(constant.name());
                rename = f.getAnnotation(JsonName.class);
                alias = f.getAnnotation(JsonAlias.class);
            } catch (NoSuchFieldException e) {
                rename = null;
                alias = null;
            }
            for (String key : keyList(Annotations.jsonKey(enumType, constant.name(), rename), alias)) {
                byKey.putIfAbsent(key, constant);
            }
        }
        return v -> {
            String name = v.getString(false);
            E constant = byKey.get(name);
            if (constant == null) {
                throw new SimdjsonError(ErrorCode.INCORRECT_TYPE);
            }
            return constant;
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
        AggregatePlan plan = aggregatePlan(type);
        return v -> deserializeAggregate(v, plan);
    }

    private static <T> Deserializer<T> pojo(Class<T> type) {
        AggregatePlan plan = aggregatePlan(type);
        return v -> deserializeAggregate(v, plan);
    }

    /**
     * Get (or build) the reflective binding plan for a record or POJO type.
     *
     * <p>Both records and POJOs share one plan representation so that the annotation features
     * ({@link org.simdjson.annotation.JsonNaming}, {@link org.simdjson.annotation.JsonAlias},
     * {@link org.simdjson.annotation.JsonDefaultValue}, {@link org.simdjson.annotation.JsonFlatten},
     * {@link org.simdjson.annotation.JsonTransparent},
     * {@link org.simdjson.annotation.JsonDenyUnknownFields}) behave identically. Plans are cached per
     * type; the per-thread {@link #PLAN_RECURSION_GUARD} turns genuine self-reference into a clear
     * error instead of an infinite loop.
     */
    private static AggregatePlan aggregatePlan(Class<?> type) {
        AggregatePlan existing = AGGREGATE_PLANS.get(type);
        if (existing != null) {
            return existing;
        }
        java.util.HashSet<Class<?>> active = PLAN_RECURSION_GUARD.get();
        if (!active.add(type)) {
            throw new IllegalArgumentException(
                    "Recursive (self-referential) type cannot be deserialized: " + type.getName());
        }
        try {
            AggregatePlan built = buildAggregatePlan(type);
            AggregatePlan raced = AGGREGATE_PLANS.putIfAbsent(type, built);
            return raced != null ? raced : built;
        } finally {
            active.remove(type);
        }
    }

    private static final ConcurrentMap<Class<?>, AggregatePlan> AGGREGATE_PLANS = new ConcurrentHashMap<>();

    /** A raw member of an aggregate: a record component or a POJO field, with its annotations. */
    private record RawMember(
            int index,
            String name,
            Class<?> type,
            java.lang.reflect.Type genericType,
            JsonName rename,
            JsonAlias alias,
            JsonIgnore ignore,
            JsonDefaultValue defaultValue,
            boolean flatten) {
    }

    private static List<RawMember> rawMembers(Class<?> type, boolean isRecord) {
        List<RawMember> members = new ArrayList<>();
        if (isRecord) {
            RecordComponent[] components = type.getRecordComponents();
            for (int i = 0; i < components.length; i++) {
                RecordComponent c = components[i];
                members.add(new RawMember(i, c.getName(), c.getType(), c.getGenericType(),
                        c.getAnnotation(JsonName.class), c.getAnnotation(JsonAlias.class),
                        c.getAnnotation(JsonIgnore.class), c.getAnnotation(JsonDefaultValue.class),
                        c.getAnnotation(JsonFlatten.class) != null));
            }
        } else {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    int mod = f.getModifiers();
                    if (Modifier.isStatic(mod) || Modifier.isTransient(mod)) {
                        continue;
                    }
                    members.add(new RawMember(members.size(), f.getName(), f.getType(), f.getGenericType(),
                            f.getAnnotation(JsonName.class), f.getAnnotation(JsonAlias.class),
                            f.getAnnotation(JsonIgnore.class), f.getAnnotation(JsonDefaultValue.class),
                            f.getAnnotation(JsonFlatten.class) != null));
                }
            }
        }
        return members;
    }

    /**
     * A precomputed, immutable plan for deserializing one record or POJO.
     *
     * @param type the aggregate type
     * @param isRecord whether {@code type} is a record
     * @param members the raw members, indexed by position
     * @param ctor fast path: constructor handle, or {@code null} in reflection fallback
     * @param ctorRefl reflection fallback constructor (used only when {@code ctor} is {@code null})
     * @param byComponent per-member binding, indexed by member position
     * @param selector the single-pass key selector built once for this aggregate
     * @param selectorToBinding selector index to member position
     * @param scanKeys raw key to member position, used by the scan fallback (see {@code useSelector})
     * @param useSelector whether {@code selector} can address every key; when false, keys are matched
     *        against {@code scanKeys} by unescaped string (empty, long, or escaped keys)
     * @param denyUnknownFields whether an unmatched key fails with {@link ErrorCode#UNKNOWN_FIELD}
     * @param hasFlatten whether any member is a {@link org.simdjson.annotation.JsonFlatten} member
     * @param transparent the single member index when the type is {@code @JsonTransparent}, else null
     */
    private record AggregatePlan(
            Class<?> type,
            boolean isRecord,
            List<RawMember> members,
            MethodHandle ctor,
            Constructor<?> ctorRefl,
            MemberBinding[] byComponent,
            KeySelector selector,
            int[] selectorToBinding,
            ConcurrentMap<String, Integer> scanKeys,
            boolean useSelector,
            boolean denyUnknownFields,
            boolean hasFlatten,
            Integer transparent) {
    }

    /**
     * How one member is bound to the JSON input.
     *
     * @param componentIndex the member position within {@link AggregatePlan#members()}
     * @param deserializer the member's deserializer, or {@code null} when ignored
     * @param optional whether an absent key is not an error (an {@code Optional} or defaulted member)
     * @param defaultValue the value substituted when absent but not required (immutable; for
     *        containers this is the {@code null} marker and a fresh container comes from
     *        {@code defaultValueFactory})
     * @param defaultValueFactory supplies a fresh default for container-typed members (so distinct
     *        deserializations never share one mutable instance), or {@code null}
     * @param ignored whether the member is skipped for deserialization
     * @param flatten whether the member's own members are inlined into the enclosing object
     * @param flattenPlan the flattened member's plan, or {@code null} when {@code flatten} is false
     */
    private record MemberBinding(
            int componentIndex,
            Deserializer<?> deserializer,
            boolean optional,
            Object defaultValue,
            java.util.function.Supplier<Object> defaultValueFactory,
            boolean ignored,
            boolean flatten,
            AggregatePlan flattenPlan) {
    }

    private static AggregatePlan buildAggregatePlan(Class<?> type) {
        boolean isRecord = type.isRecord();
        List<RawMember> members = rawMembers(type, isRecord);
        MemberBinding[] byComponent = new MemberBinding[members.size()];
        List<String> keys = new ArrayList<>();
        List<Integer> selectorToBinding = new ArrayList<>();

        for (RawMember m : members) {
            boolean ignored = Annotations.skip(m.ignore(), false);
            boolean flatten = m.flatten() && !ignored;
            AggregatePlan flattenPlan = null;
            if (flatten) {
                if (!isFlattenableAggregate(m.type())) {
                    throw new IllegalArgumentException("@JsonFlatten member " + type.getName() + "."
                            + m.name() + " must be a record or concrete POJO type");
                }
                if (m.type().isAnnotationPresent(JsonTransparent.class)) {
                    // A transparent type has no member keys to inline: flattening it is ambiguous.
                    throw new IllegalArgumentException("@JsonFlatten member " + type.getName() + "."
                            + m.name() + " must not be a @JsonTransparent type");
                }
                flattenPlan = aggregatePlan(m.type());
            }
            boolean optional = isOptional(m.genericType())
                    || Annotations.defaulted(type, m.defaultValue());
            java.util.function.Supplier<Object> defaultFactory = defaultFactory(m.type(), isOptional(m.genericType()));
            Object defaultValue = defaultFactory != null ? null : defaultFor(m.type());
            byComponent[m.index()] = new MemberBinding(m.index(),
                    ignored ? null : forType(m.genericType()), optional, defaultValue, defaultFactory,
                    ignored, flatten, flattenPlan);
            if (ignored || flatten) {
                continue;
            }
            for (String key : keyList(Annotations.jsonKey(type, m.name(), m.rename()), m.alias())) {
                keys.add(key);
                selectorToBinding.add(m.index());
            }
        }

        boolean hasFlatten = false;
        for (MemberBinding b : byComponent) {
            if (b != null && b.flatten()) {
                hasFlatten = true;
                break;
            }
        }

        Integer transparent = transparentComponent(type, members);
        if (transparent != null) {
            RawMember m = members.get(transparent);
            keys.clear();
            selectorToBinding.clear();
            keys.add(Annotations.jsonKey(type, m.name(), m.rename()));
            selectorToBinding.add(transparent);
            // A transparent type is (de)serialized as its single member's bare value, so a
            // @JsonFlatten on that member is ignored (matching the serializer); the flatten flags do
            // not apply and the merged-key check below must not run.
            hasFlatten = false;
        }

        MethodHandle ctor = null;
        Constructor<?> ctorRefl = null;
        if (isRecord) {
            Class<?>[] paramTypes = new Class<?>[members.size()];
            for (RawMember m : members) {
                paramTypes[m.index()] = m.type();
            }
            Constructor<?> canonical;
            try {
                canonical = type.getDeclaredConstructor(paramTypes);
            } catch (NoSuchMethodException e) {
                throw new IllegalArgumentException(
                        "Record type has no canonical constructor: " + type.getName(), e);
            }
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
                try {
                    canonical.setAccessible(true);
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException(
                            "Cannot access canonical constructor of " + type.getName(), e);
                }
                ctorRefl = canonical;
            }
        } else {
            Constructor<?> noArg;
            try {
                noArg = type.getDeclaredConstructor();
            } catch (NoSuchMethodException e) {
                throw new IllegalArgumentException(
                        "POJO must have a no-arg constructor: " + type.getName(), e);
            }
            MethodHandles.Lookup lookup = tryPrivateLookup(type);
            if (lookup != null) {
                try {
                    ctor = lookup.unreflectConstructor(noArg);
                } catch (IllegalAccessException e) {
                    ctor = null;
                }
            }
            if (ctor == null) {
                try {
                    noArg.setAccessible(true);
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException(
                            "Cannot access constructor of " + type.getName(), e);
                }
                ctorRefl = noArg;
            }
        }

        int[] selectorMap = new int[selectorToBinding.size()];
        for (int i = 0; i < selectorMap.length; i++) {
            selectorMap[i] = selectorToBinding.get(i);
        }
        // A KeySelector cannot represent empty keys, keys longer than 63 characters, or keys with a
        // backslash/double-quote (they cannot be compared raw). Such keys force the scan fallback,
        // mirroring the C++ long-keys/escaped-keys fallback (annotations.h).
        boolean useSelector = true;
        ConcurrentMap<String, Integer> scanKeys = new ConcurrentHashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            if (k.isEmpty() || k.length() > KeySelector.MAX_KEY_LENGTH
                    || k.indexOf('\\') >= 0 || k.indexOf('"') >= 0) {
                useSelector = false;
            }
            Integer previous = scanKeys.putIfAbsent(k, selectorToBinding.get(i));
            if (previous != null) {
                // Two distinct members resolve to the same JSON key (for example an @JsonAlias that
                // collides with another member's name). Reject at plan-build time with a clear
                // message, in both the selector and the scan path (the KeySelector would otherwise
                // throw a low-level error, and the scan path would silently pick one).
                throw new IllegalArgumentException("Duplicate JSON key \"" + k + "\" maps to members "
                        + previous + " and " + selectorToBinding.get(i) + " of " + type.getName());
            }
        }
        KeySelector selector;
        if (useSelector) {
            selector = new KeySelector(keys);
        } else {
            selector = new KeySelector();
        }
        // deny_unknown_fields is type-scoped, but a flattened type merges into the enclosing object's
        // key space. A strict participant (this type, or any flattened descendant) must therefore
        // reject keys unmatched by the whole merged aggregate, otherwise the strictness would be
        // silently lost.
        boolean denyUnknown = type.isAnnotationPresent(JsonDenyUnknownFields.class);
        if (!denyUnknown) {
            for (MemberBinding b : byComponent) {
                if (b != null && b.flatten() && isStrict(b.flattenPlan())) {
                    denyUnknown = true;
                    break;
                }
            }
        }
        AggregatePlan plan = new AggregatePlan(type, isRecord, members, ctor, ctorRefl, byComponent,
                selector, selectorMap, scanKeys, useSelector,
                denyUnknown, hasFlatten, transparent);
        if (hasFlatten) {
            // Reject a key that this type's own members and its flattened children both claim; the
            // per-type check above only covers this type's own keys.
            java.util.Map<String, Integer> merged = new java.util.HashMap<>(scanKeys);
            checkFlattenKeyCollisions(plan, new java.util.HashSet<>(java.util.Set.of(type)), merged, type);
        }
        return plan;
    }

    /**
     * Reject a merged (flatten-aware) key collision: a member key that a flattened child also
     * declares would make one of the two unreachable during the walk. The per-type check above only
     * sees a type's own keys; a flattened member merges into the enclosing object's key space (the
     * C++ key_selector covers that merged space and rejects duplicates), so this recurses over the
     * flattened children to reject the collision instead of silently dropping the shadowed member.
     *
     * @param plan the plan whose flattened children are checked
     * @param active the flatten types on the current path (guards against a flatten cycle)
     * @param merged the JSON keys already claimed, mapped to the member position that claimed them
     * @param root the enclosing type named in the error message
     */
    private static void checkFlattenKeyCollisions(AggregatePlan plan,
            java.util.Set<Class<?>> active, java.util.Map<String, Integer> merged, Class<?> root) {
        for (MemberBinding b : plan.byComponent()) {
            if (b == null || !b.flatten()) {
                continue;
            }
            AggregatePlan child = b.flattenPlan();
            if (!active.add(child.type())) {
                continue; // a flatten cycle
            }
            try {
                for (String k : child.scanKeys().keySet()) {
                    if (merged.putIfAbsent(k, b.componentIndex()) != null) {
                        throw new IllegalArgumentException("Duplicate JSON key \"" + k
                                + "\" in the flattened aggregate " + root.getName()
                                + " (a member key is also produced by a flattened member)");
                    }
                }
                checkFlattenKeyCollisions(child, active, merged, root);
            } finally {
                // Remove on the way out: the active set is the current path only, so a diamond
                // (two flattened members that both flatten the same type) still sees the second path
                // and rejects the duplicate keys it introduces.
                active.remove(child.type());
            }
        }
    }

    /** Whether {@code plan} (or any type flattened into it) declares {@code @JsonDenyUnknownFields}. */
    private static boolean isStrict(AggregatePlan plan) {
        if (plan.denyUnknownFields()) {
            return true;
        }
        for (MemberBinding b : plan.byComponent()) {
            if (b != null && b.flatten() && isStrict(b.flattenPlan())) {
                return true;
            }
        }
        return false;
    }

    private static List<String> keyList(String primary, JsonAlias alias) {
        List<String> out = new ArrayList<>();
        out.add(primary);
        for (String a : Annotations.aliases(alias)) {
            if (!out.contains(a)) {
                out.add(a);
            }
        }
        return out;
    }

    /**
     * Whether {@code type} is an aggregate that can be flattened: a record, or a concrete class that
     * is not itself a scalar, enum, optional or container (those have dedicated deserializers and no
     * member keys to inline).
     */
    public static boolean isFlattenableAggregate(Class<?> type) {
        if (type.isRecord()) {
            return true;
        }
        if (type.isPrimitive() || type.isEnum() || type.isInterface()
                || Modifier.isAbstract(type.getModifiers()) || type.isArray()) {
            return false;
        }
        if (CharSequence.class.isAssignableFrom(type) || Number.class.isAssignableFrom(type)
                || Boolean.class == type || Character.class == type || type == Optional.class) {
            return false;
        }
        if (Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type)
                || Iterable.class.isAssignableFrom(type)) {
            return false;
        }
        // Flatten inlines a value's own members, so only user aggregates make sense. A library class
        // (java.*, javax.*, jdk.*, sun.*) either has no serializable members (Date, Class, Thread) or
        // is a scalar we already excluded; flattening one silently produces nothing useful.
        String name = type.getName();
        return !name.startsWith("java.") && !name.startsWith("javax.")
                && !name.startsWith("jdk.") && !name.startsWith("sun.")
                && !name.startsWith("com.sun.");
    }

    /** The single non-(deserialize-)ignored member index when the type is {@code @JsonTransparent}. */
    private static Integer transparentComponent(Class<?> type, List<RawMember> members) {
        if (!type.isAnnotationPresent(JsonTransparent.class)) {
            return null;
        }
        List<Integer> active = new ArrayList<>();
        for (RawMember m : members) {
            if (!Annotations.skip(m.ignore(), false)) {
                active.add(m.index());
            }
        }
        if (active.size() != 1) {
            throw new IllegalArgumentException("@JsonTransparent type " + type.getName()
                    + " requires exactly one non-ignored member, found " + active.size());
        }
        return active.get(0);
    }

    /**
     * A supplier of a fresh default container for {@code type}, or {@code null} for immutable types
     * (whose single default can be shared). Prevents distinct deserializations from aliasing one
     * mutable container instance held in the cached plan.
     */
    private static java.util.function.Supplier<Object> defaultFactory(Class<?> type, boolean isOptional) {
        if (isOptional) {
            return () -> Optional.empty();
        }
        if (type == List.class || type == Collection.class || type == Iterable.class) {
            return ArrayList::new;
        }
        if (type == Set.class) {
            return HashSet::new;
        }
        if (type == Map.class) {
            return LinkedHashMap::new;
        }
        // A concrete container subtype (for example ArrayList, HashSet, LinkedHashMap) must also
        // default to a fresh empty container, matching the interface cases above; otherwise a
        // defaulted member of a concrete container type would wrongly stay null.
        if (!type.isInterface() && !Modifier.isAbstract(type.getModifiers())) {
            if (Collection.class.isAssignableFrom(type)) {
                return (java.util.function.Supplier<Object>) (java.util.function.Supplier<?>) collectionFactory(type);
            }
            if (Map.class.isAssignableFrom(type)) {
                return (java.util.function.Supplier<Object>) (java.util.function.Supplier<?>) mapFactory(type);
            }
        }
        return null;
    }

    /**
     * The immutable default for a member whose type is not an optional and not a container (those are
     * handled by {@link #defaultFactory}): a zero for primitives, else {@code null}.
     */
    private static Object defaultFor(Class<?> type) {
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

    /** A per-deserialization call frame for one aggregate node (members and nested flatten children). */
    private static final class Frame {
        final AggregatePlan plan;
        final Object[] args;
        final boolean[] seen;
        final Frame[] flattenChildren;
        Object instance;

        Frame(AggregatePlan plan) {
            this.plan = plan;
            this.args = new Object[plan.members().size()];
            this.seen = new boolean[plan.members().size()];
            this.flattenChildren = new Frame[plan.members().size()];
            if (!plan.isRecord()) {
                // A POJO is mutated in place, so its instance must exist before any field is set.
                // Records are constructed once at the end from accumulated arguments.
                this.instance = newInstance(plan);
            }
        }

        Frame flattenFrame(int componentIndex) {
            Frame f = flattenChildren[componentIndex];
            if (f == null) {
                f = new Frame(plan.byComponent()[componentIndex].flattenPlan());
                flattenChildren[componentIndex] = f;
            }
            return f;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T deserializeAggregate(OnDemandValue value, AggregatePlan plan) {
        Frame root = new Frame(plan);
        if (plan.transparent() != null) {
            MemberBinding b = plan.byComponent()[plan.transparent()];
            Object member = b.deserializer().deserialize(value);
            return (T) constructTransparent(plan, member);
        }
        ErrorCode walk = walkFields(value.getObject(), plan, root);
        if (walk != ErrorCode.SUCCESS) {
            throw new SimdjsonError(walk);
        }
        return (T) constructFrame(root);
    }

    private static ErrorCode walkFields(OnDemandObject object, AggregatePlan plan, Frame root) {
        if (!plan.denyUnknownFields() && !plan.hasFlatten() && plan.useSelector()) {
            // Fast path: every member is addressed by the selector directly, so the standard
            // single-pass key_selector walk handles both matching and iteration errors.
            return object.forEach(plan.selector(), (index, fieldValue) -> {
                int bindingIndex = plan.selectorToBinding()[index];
                MemberBinding binding = plan.byComponent()[bindingIndex];
                Object parsed = binding.deserializer().deserialize(fieldValue);
                root.seen[bindingIndex] = true;
                if (plan.isRecord()) {
                    root.args[bindingIndex] = parsed;
                } else {
                    setMember(root, bindingIndex, parsed);
                }
                return ErrorCode.SUCCESS;
            });
        }
        // Slow path (flatten members and/or strict unknown-field checking): walk every field so
        // unmatched keys can be reported and flattened keys routed to their child. The key is
        // unescaped exactly once here (unescapedKey() consumes it), so the resolved string is passed
        // down to the flatten children instead of re-reading the consumed key.
        return object.forEachField(field -> {
            String key = resolveKey(plan, field);
            if (!offerKey(root, key, field.value()) && plan.denyUnknownFields()) {
                return ErrorCode.UNKNOWN_FIELD;
            }
            return ErrorCode.SUCCESS;
        });
    }

    /**
     * Resolve a field's key to a {@link String}, unescaping only when needed. The raw key is used when
     * the object's selector/scan table contains it verbatim; otherwise it is unescaped once.
     */
    private static String resolveKey(AggregatePlan plan, OnDemandField field) {
        if (plan.useSelector()) {
            int matched = plan.selector().matchRawKey(field.key());
            if (matched != KeySelector.KEY_ESCAPED) {
                // A direct hit, or a miss: both avoid unescaping (a miss cannot be an escaped match).
                return matched >= 0 ? plan.selector().key(matched) : field.key().toString();
            }
            return field.unescapedKey();
        }
        if (!needsScan(field.key())) {
            String raw = field.key().toString();
            return plan.scanKeys().containsKey(raw) ? raw : field.unescapedKey();
        }
        return field.unescapedKey();
    }

    /**
     * Try to route one already-resolved JSON key into {@code frame} or, failing that, one of its
     * flattened children.
     *
     * @param key the field's key, already unescaped when necessary
     * @return true when the key matched (and its value was consumed)
     */
    private static boolean offerKey(Frame frame, String key, OnDemandValue value) {
        AggregatePlan plan = frame.plan;
        int bindingIndex = -1;
        if (plan.useSelector()) {
            Integer matched = plan.selector().matchIndex(key).orElse(null);
            if (matched != null) {
                bindingIndex = plan.selectorToBinding()[matched];
            }
        } else {
            Integer idx = plan.scanKeys().get(key);
            if (idx != null) {
                bindingIndex = idx;
            }
        }
        if (bindingIndex >= 0) {
            MemberBinding binding = plan.byComponent()[bindingIndex];
            Object parsed = binding.deserializer().deserialize(value);
            frame.seen[bindingIndex] = true;
            if (frame.plan.isRecord()) {
                frame.args[bindingIndex] = parsed;
            } else {
                setMember(frame, bindingIndex, parsed);
            }
            return true;
        }
        for (MemberBinding binding : plan.byComponent()) {
            if (binding != null && binding.flatten()) {
                Frame child = frame.flattenFrame(binding.componentIndex());
                if (offerKey(child, key, value)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether a raw key requires unescaping before it can be looked up. */
    private static boolean needsScan(RawJsonString rawKey) {
        int i = 0;
        while (true) {
            byte b = rawKey.charAt(i++);
            if (b == '"') {
                return false;
            }
            if (b == '\\') {
                return true;
            }
        }
    }

    private static void setMember(Frame frame, int componentIndex, Object parsed) {
        AggregatePlan plan = frame.plan;
        RawMember m = plan.members().get(componentIndex);
        MethodHandle setter = fieldSetter(componentIndex, plan, m);
        try {
            if (setter != null) {
                setter.invoke(frame.instance, parsed);
            } else {
                accessField(plan.type(), m.name()).set(frame.instance, parsed);
            }
        } catch (Throwable e) {
            throw new IllegalArgumentException(
                    "Failed to set " + plan.type().getName() + "." + m.name(), e);
        }
    }

    private static final ConcurrentMap<Class<?>, MethodHandle[]> SETTER_CACHE = new ConcurrentHashMap<>();

    private static MethodHandle fieldSetter(int componentIndex, AggregatePlan plan, RawMember m) {
        MethodHandle[] setters = SETTER_CACHE.computeIfAbsent(plan.type(), t -> {
            MethodHandles.Lookup lookup = tryPrivateLookup(t);
            MethodHandle[] out = new MethodHandle[plan.members().size()];
            if (lookup == null) {
                return out;
            }
            for (int i = 0; i < out.length; i++) {
                try {
                    out[i] = lookup.unreflectSetter(accessField(t, plan.members().get(i).name()));
                } catch (IllegalAccessException e) {
                    out[i] = null;
                }
            }
            return out;
        });
        return setters[componentIndex];
    }

    private static Field accessField(Class<?> type, String name) {
        return FIELD_BY_NAME.computeIfAbsent(type, t -> new ConcurrentHashMap<>())
                .computeIfAbsent(name, n -> findField(type, n));
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field field = c.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                // continue with the superclass
            }
        }
        throw new IllegalArgumentException("No field " + name + " on " + type.getName());
    }

    private static final ConcurrentMap<Class<?>, ConcurrentMap<String, Field>> FIELD_BY_NAME =
            new ConcurrentHashMap<>();

    /** Assemble a node: build flattened children first, then fill absent members and construct. */
    private static Object constructFrame(Frame frame) {
        AggregatePlan plan = frame.plan;
        for (MemberBinding binding : plan.byComponent()) {
            if (binding == null || !binding.flatten()) {
                continue;
            }
            Frame child = frame.flattenFrame(binding.componentIndex());
            Object childObject = constructFrame(child);
            if (plan.isRecord()) {
                frame.args[binding.componentIndex()] = childObject;
                frame.seen[binding.componentIndex()] = true;
            } else {
                setMember(frame, binding.componentIndex(), childObject);
            }
        }
        return constructNode(frame);
    }

    /** Construct the object represented by {@code frame}, or fail with the appropriate error. */
    private static Object constructNode(Frame frame) {
        AggregatePlan plan = frame.plan;
        if (plan.isRecord()) {
            for (int i = 0; i < plan.members().size(); i++) {
                if (frame.seen[i]) {
                    continue;
                }
                MemberBinding b = plan.byComponent()[i];
                if (b.ignored() || b.optional()) {
                    frame.args[i] = b.defaultValueFactory() != null
                            ? b.defaultValueFactory().get() : b.defaultValue();
                } else if (b.flatten()) {
                    frame.args[i] = constructFrame(frame.flattenFrame(i));
                } else {
                    throw new SimdjsonError(ErrorCode.NO_SUCH_FIELD);
                }
            }
            return newInstance(plan, frame.args);
        }
        return frame.instance;
    }

    /** Construct a {@code @JsonTransparent} aggregate from its single member value. */
    private static Object constructTransparent(AggregatePlan plan, Object member) {
        if (plan.isRecord()) {
            int active = plan.transparent();
            Object[] args = new Object[plan.members().size()];
            for (int i = 0; i < args.length; i++) {
                if (i != active) {
                    MemberBinding b = plan.byComponent()[i];
                    args[i] = b == null ? null
                            : (b.defaultValueFactory() != null ? b.defaultValueFactory().get()
                                    : b.defaultValue());
                }
            }
            args[active] = member;
            return newInstance(plan, args);
        }
        Frame frame = new Frame(plan);
        setMember(frame, plan.transparent(), member);
        return frame.instance;
    }

    private static Object newInstance(AggregatePlan plan) {
        try {
            return plan.ctor() != null ? plan.ctor().invoke() : plan.ctorRefl().newInstance();
        } catch (Throwable e) {
            throw new IllegalArgumentException(
                    "Failed to construct " + plan.type().getName() + " during deserialization", e);
        }
    }

    private static Object newInstance(AggregatePlan plan, Object[] args) {
        try {
            return plan.ctor() != null ? plan.ctor().invoke(args) : plan.ctorRefl().newInstance(args);
        } catch (Throwable e) {
            throw new IllegalArgumentException(
                    "Failed to construct " + plan.type().getName() + " during deserialization", e);
        }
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
            // The concepts.h detection constraints drive this dispatch: a string-keyed map, an
            // appendable (indexable) container with an element deserializer, or an optional. A
            // container subtype (ArrayList, HashSet, LinkedHashMap, ...) is instantiated through the
            // found concrete class; the interfaces themselves get their standard implementation.
            java.lang.reflect.Type raw = pt.getRawType();
            if (Concepts.isOptional(type)) {
                return forOptional(forType(pt.getActualTypeArguments()[0]));
            }
            if (Concepts.isStringKeyedMap(type)) {
                Deserializer<?> value = forType(pt.getActualTypeArguments()[1]);
                if (raw instanceof Class<?> mc && mc != Map.class && !mc.isInterface()
                        && !Modifier.isAbstract(mc.getModifiers())) {
                    return forMapOf(mapFactory(mc), value);
                }
                return forMap(value);
            }
            if (Concepts.isAppendableContainer(type)) {
                Deserializer<?> element = forType(pt.getActualTypeArguments()[0]);
                if (raw == Set.class) {
                    return forSet(element);
                }
                if (raw instanceof Class<?> lc && lc != List.class
                        && !lc.isInterface() && !Modifier.isAbstract(lc.getModifiers())) {
                    return forCollection(element, collectionFactory(lc));
                }
                return forList(element);
            }
            if (raw instanceof Class<?> rc) {
                return resolveClass(rc);
            }
        }
        throw new IllegalArgumentException("No StdDeserializer for type: " + type.getTypeName());
    }

    /** A supplier that instantiates a concrete {@link Map} subtype via its no-arg constructor. */
    @SuppressWarnings("unchecked")
    private static <V, M extends Map<String, V>> java.util.function.Supplier<M> mapFactory(Class<?> mapType) {
        return () -> {
            try {
                return (M) mapType.getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalArgumentException(
                        "Cannot instantiate map type " + mapType.getName(), e);
            }
        };
    }

    /** A supplier that instantiates a concrete {@link Collection} subtype via its no-arg constructor. */
    @SuppressWarnings("unchecked")
    private static <E, C extends Collection<E>> java.util.function.Supplier<C> collectionFactory(
            Class<?> collectionType) {
        return () -> {
            try {
                return (C) collectionType.getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalArgumentException(
                        "Cannot instantiate collection type " + collectionType.getName(), e);
            }
        };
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
        // A class with a public (String) constructor is read from a JSON string, the Java analogue
        // of the C++ string_view_like / constructible_from_string_view concepts (newtype wrappers
        // such as Email, Slug, ...). Explicit scalar types above take precedence.
        if (Concepts.isConstructibleFromStringView(type)) {
            Constructor<?> stringCtor;
            try {
                stringCtor = type.getConstructor(String.class);
            } catch (NoSuchMethodException e) {
                stringCtor = null;
            }
            if (stringCtor != null) {
                final Constructor<?> ctor = stringCtor;
                return v -> {
                    String text = v.getString(false);
                    try {
                        return ctor.newInstance(text);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalArgumentException(
                                "Cannot construct " + type.getName() + " from a JSON string", e);
                    }
                };
            }
        }
        // Any other concrete class is treated as a POJO (a MethodHandle-based plan). This includes
        // POJOs nested as record components or inside containers; interfaces and abstract classes
        // fail in buildAggregatePlan with a clear message.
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