package org.simdjson.internal;

/**
 * The mode used with {@code dom_parser_implementation.stage1}.
 *
 * <p>Port of the C++ {@code simdjson::stage1_mode} enum declared in
 * {@code internal/dom_parser_implementation.h}:
 * <ol>
 *   <li>{@link #REGULAR} expects a fully formed JSON document.</li>
 *   <li>{@link #STREAMING_PARTIAL} expects a possibly truncated input within a
 *       stream of JSON documents.</li>
 *   <li>{@link #STREAMING_FINAL} allows us to truncate final unterminated
 *       strings. It is useful in conjunction with {@link #STREAMING_PARTIAL}.</li>
 * </ol>
 */
public enum Stage1Mode {

    /** A fully formed JSON document. */
    REGULAR,

    /** A possibly truncated input within a stream of JSON documents. */
    STREAMING_PARTIAL,

    /** Allows truncating final unterminated strings (with STREAMING_PARTIAL). */
    STREAMING_FINAL,

    /** A possibly truncated RFC 7464 JSON text sequence. */
    JSON_SEQUENCE_PARTIAL,

    /** A final RFC 7464 JSON text sequence. */
    JSON_SEQUENCE_FINAL,

    /** A possibly truncated comma-separated stream of JSON documents. */
    COMMA_DELIMITED_PARTIAL,

    /** A final comma-separated stream of JSON documents. */
    COMMA_DELIMITED_FINAL;

    /**
     * Returns {@code true} if the mode is a streaming mode. Port of the C++
     * {@code is_streaming(stage1_mode)} helper, which treats everything except
     * {@link #REGULAR} as streaming.
     */
    public boolean isStreaming() {
        return this != REGULAR;
    }
}
