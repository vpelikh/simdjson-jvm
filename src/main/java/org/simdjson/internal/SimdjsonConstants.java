package org.simdjson.internal;

/**
 * Portability and size constants ported from the C++ headers
 * {@code base.h} and {@code common_defs.h}.
 *
 * <p>Only the C++ compile-time constants are ported here, 1:1:
 * <ul>
 *   <li>{@code SIMDJSON_MAXSIZE_BYTES}, {@code SIMDJSON_MAX_DEPTH},
 *       {@code SIMDJSON_PADDING}, {@code DEFAULT_MAX_DEPTH} (from {@code base.h});</li>
 *   <li>{@code SIMDJSON_UTF8VALIDATION}, {@code SIMDJSON_ENABLE_NAN_INF},
 *       {@code SIMDJSON_AVX512_ALLOWED} (from {@code common_defs.h}).</li>
 * </ul>
 */
public final class SimdjsonConstants {

    /**
     * The maximum document size supported by simdjson
     * ({@code SIMDJSON_MAXSIZE_BYTES = 0xFFFFFFFF}).
     */
    public static final long SIMDJSON_MAXSIZE_BYTES = 0xFFFFFFFFL;

    /**
     * The maximum depth of nested objects and arrays supported by simdjson.
     * A depth of {@code SIMDJSON_MAXSIZE_BYTES/2} is not reasonable and would
     * be adversarial, but it serves as an upper bound for validation purposes
     * ({@code SIMDJSON_MAX_DEPTH = SIMDJSON_MAXSIZE_BYTES/2}).
     */
    public static final long SIMDJSON_MAX_DEPTH = SIMDJSON_MAXSIZE_BYTES / 2;

    /**
     * The amount of padding needed in a buffer to parse JSON
     * ({@code SIMDJSON_PADDING = 64}). The input buffer should be readable up
     * to {@code buf + SIMDJSON_PADDING}.
     */
    public static final int SIMDJSON_PADDING = 64;

    /**
     * The default batch size used by {@code parse_many}/{@code iterate_many}
     * ({@code ondemand::DEFAULT_BATCH_SIZE = dom::DEFAULT_BATCH_SIZE = 1000000}).
     */
    public static final long DEFAULT_BATCH_SIZE = 1_000_000L;

    /**
     * The minimum batch size used by {@code parse_many}/{@code iterate_many}
     * ({@code MINIMAL_BATCH_SIZE = 32}). Batch sizes below this are raised to it.
     */
    public static final int MINIMAL_BATCH_SIZE = 32;

    /**
     * By default, simdjson supports this many nested objects and arrays
     * ({@code DEFAULT_MAX_DEPTH = 1024}). This is the default for
     * {@code parser::max_depth()}.
     */
    public static final int DEFAULT_MAX_DEPTH = 1024;

    /**
     * It is wasteful to allocate memory for tiny documents (e.g. 4 bytes).
     * Send a single constant to express the minimum document capacity
     * ({@code base.h} {@code MINIMAL_DOCUMENT_CAPACITY = 32}).
     */
    public static final int MINIMAL_DOCUMENT_CAPACITY = 32;

    /**
     * Whether UTF-8 validation is enabled ({@code SIMDJSON_UTF8VALIDATION = 1}).
     */
    public static final boolean SIMDJSON_UTF8VALIDATION = true;

    /**
     * Whether non-standard {@code NaN}/{@code Infinity} constants are accepted
     * ({@code SIMDJSON_ENABLE_NAN_INF = 0} by default).
     */
    public static final boolean SIMDJSON_ENABLE_NAN_INF = false;

    /**
     * Whether AVX-512 is allowed ({@code SIMDJSON_AVX512_ALLOWED = 1}).
     */
    public static final boolean SIMDJSON_AVX512_ALLOWED = true;

    private SimdjsonConstants() {
        // no instantiation
    }
}