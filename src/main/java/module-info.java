/**
 * simdjson-java: a Java port of the simdjson library.
 *
 * <p>A high-performance JSON parser. Uses the Java Foreign Function &amp; Memory API
 * ({@code java.base}'s {@code java.lang.foreign}) for native, padded buffers, and the
 * Vector API ({@code jdk.incubator.vector}) for the SIMD backend.
 *
 * <p>This module exports the public API in {@code org.simdjson} (and the DOM layer in
 * {@code org.simdjson.dom}). The Vector API ({@code jdk.incubator.vector}) powers the
 * single SIMD backend implemented internally in {@code org.simdjson.vector}.
 * </p>
 */
module org.simdjson {
    requires jdk.incubator.vector;

    exports org.simdjson;
    exports org.simdjson.annotation;
    exports org.simdjson.builder;
    exports org.simdjson.convert;
    exports org.simdjson.dom;
    exports org.simdjson.ondemand;
}
