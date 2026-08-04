package org.simdjson;

/**
 * Stream format for {@code parse_many}/{@code iterate_many}.
 *
 * <p>Port of the C++ {@code simdjson::stream_format} enum ({@code base.h}).
 */
public enum StreamFormat {

    /** Whitespace-delimited JSON documents (default, includes NDJSON/JSONL). */
    WHITESPACE_DELIMITED,

    /** RFC 7464 JSON text sequences (RS-delimited). */
    JSON_SEQUENCE,

    /** Comma-separated JSON documents (e.g. {@code {...},{...},{...}}). */
    COMMA_DELIMITED,

    /**
     * A single JSON array whose elements are iterated as comma-separated documents
     * (e.g. {@code [{...},{...},{...}]}). The parser strips the outer {@code [} / {@code ]}
     * plus any surrounding JSON whitespace (space, tab, LF, CR) and then behaves like
     * {@link #COMMA_DELIMITED} over the remaining bytes.
     */
    COMMA_DELIMITED_ARRAY,

    /**
     * NDJSON/JSON Lines where each document occupies exactly one line: documents are
     * separated by line feeds and no document contains a raw line feed. Same inputs as
     * {@link #WHITESPACE_DELIMITED}, but the stronger guarantee lets the parser find the
     * end of a document without walking it. On on-demand {@code iterate_many}, an unread
     * remainder may be skipped by jumping to the next line feed without structure-validating
     * that remainder. Use {@link #WHITESPACE_DELIMITED} if unsure.
     */
    NEWLINE_DELIMITED
}