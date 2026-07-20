package org.simdjson;

import org.simdjson.generic.stage1.JsonMinifier;
import org.simdjson.generic.stage1.Utf8Validator;

import java.lang.foreign.MemorySegment;

/**
 * Top-level entry points for the simdjson-java library.
 *
 * <p>Port of the free functions in the C++ {@code implementation.h} /
 * {@code src/implementation.cpp}, specifically the {@code minify} and
 * {@code validate_utf8} entry points, grouped here as static convenience methods.
 *
 * <p>The Vector API (SIMD) backend is the library's single backend. The module's
 * {@code requires jdk.incubator.vector} guarantees the Vector API is present whenever
 * the library resolves, and the JIT lowers vector operations to per-lane scalar
 * instructions on hosts without SIMD, so no separate scalar fallback backend is
 * required.
 */
public final class Simdjson {

    private Simdjson() {
        // utility class; no instantiation
    }

    /**
     * Minify the given JSON document: remove insignificant whitespace without parsing or
     * validating the structure.
     *
     * <p>Writes the minified document into the caller-supplied {@code dst} segment, which
     * must be able to hold up to {@code len + SIMDJSON_PADDING} bytes.
     *
     * @param buf a segment beginning at the JSON document
     * @param len the number of bytes of content in {@code buf}
     * @param dst the segment to write the minified document into
     * @return the number of bytes written to {@code dst}
     * @throws SimdjsonError if minification fails
     */
    public static long minify(MemorySegment buf, long len, MemorySegment dst) {
        return JsonMinifier.minify(buf, len, dst);
    }

    /**
     * Validate that the given byte range is valid UTF-8.
     *
     * @param buf a segment beginning at the string to validate
     * @param len the number of bytes of content in {@code buf}
     * @return {@code true} if and only if the string is valid UTF-8
     */
    public static boolean validateUtf8(MemorySegment buf, long len) {
        return Utf8Validator.validateUtf8(buf, len);
    }

    /**
     * Validate that the whole segment is valid UTF-8.
     *
     * @param buf the string to validate
     * @return {@code true} if and only if the string is valid UTF-8
     */
    public static boolean validateUtf8(MemorySegment buf) {
        return validateUtf8(buf, buf.byteSize());
    }
}