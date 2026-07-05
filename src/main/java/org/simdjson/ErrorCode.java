package org.simdjson;

import org.simdjson.internal.ErrorTables;

/**
 * All possible errors returned by simdjson. These error codes are subject to change
 * and not all simdjson kernels return the same error code given the same input: it is not
 * well defined which error a given input should produce.
 *
 * <p>Only {@link #SUCCESS} evaluates to {@code false} for {@link #isError()}. All other
 * error codes evaluate to {@code true}.
 *
 * <p>This is a port of the C++ {@code simdjson::error_code} enum ({@code error.h}).
 * The ordinal of each constant matches the C++ enum value.
 */
public enum ErrorCode {

    /** No error. */
    SUCCESS(0),
    /** This parser can't support a document that big. */
    CAPACITY(1),
    /** Error allocating memory, most likely out of memory. */
    MEMALLOC(2),
    /** Something went wrong, this is a generic error. Fatal/unrecoverable error. */
    TAPE_ERROR(3),
    /** Your document exceeds the user-specified depth limitation. */
    DEPTH_ERROR(4),
    /** Problem while parsing a string. */
    STRING_ERROR(5),
    /** Problem while parsing an atom starting with the letter 't'. */
    T_ATOM_ERROR(6),
    /** Problem while parsing an atom starting with the letter 'f'. */
    F_ATOM_ERROR(7),
    /** Problem while parsing an atom starting with the letter 'n'. */
    N_ATOM_ERROR(8),
    /** Problem while parsing a number. */
    NUMBER_ERROR(9),
    /** The integer value exceeds 64 bits. */
    BIGINT_ERROR(10),
    /** The input is not valid UTF-8. */
    UTF8_ERROR(11),
    /** Unknown error, or uninitialized document. */
    UNINITIALIZED(12),
    /** No structural element found. */
    EMPTY(13),
    /** Found unescaped characters in a string. */
    UNESCAPED_CHARS(14),
    /** Missing quote at the end. */
    UNCLOSED_STRING(15),
    /** Unsupported architecture. */
    UNSUPPORTED_ARCHITECTURE(16),
    /** JSON element has a different type than user expected. */
    INCORRECT_TYPE(17),
    /** JSON number does not fit in 64 bits. */
    NUMBER_OUT_OF_RANGE(18),
    /** JSON array index too large. */
    INDEX_OUT_OF_BOUNDS(19),
    /** JSON field not found in object. */
    NO_SUCH_FIELD(20),
    /** Error reading a file. */
    IO_ERROR(21),
    /** Invalid JSON pointer syntax. */
    INVALID_JSON_POINTER(22),
    /** Invalid URI fragment. */
    INVALID_URI_FRAGMENT(23),
    /** Indicative of a bug in simdjson. */
    UNEXPECTED_ERROR(24),
    /** Parser is already in use. */
    PARSER_IN_USE(25),
    /**
     * Tried to iterate an array or object out of order (checked when
     * SIMDJSON_DEVELOPMENT_CHECKS=1).
     */
    OUT_OF_ORDER_ITERATION(26),
    /** The JSON doesn't have enough padding for simdjson to safely parse it. */
    INSUFFICIENT_PADDING(27),
    /** The document ends early. Fatal/unrecoverable error. */
    INCOMPLETE_ARRAY_OR_OBJECT(28),
    /** A scalar document is treated as a value. */
    SCALAR_DOCUMENT_AS_VALUE(29),
    /** Attempted to access location outside of document. */
    OUT_OF_BOUNDS(30),
    /** Unexpected trailing content in the JSON input. */
    TRAILING_CONTENT(31),
    /** The capacity was exceeded, we cannot allocate enough memory. */
    OUT_OF_CAPACITY(32),
    /** The JSON object has a field that does not map to any member of the target type ({@code deny_unknown_fields}). */
    UNKNOWN_FIELD(33),
    /** Placeholder for end of error code list. */
    NUM_ERROR_CODES(34);

    private final int code;

    ErrorCode(int code) {
        this.code = code;
    }

    /**
     * The numeric value of this error code, matching the C++ {@code error_code} enum.
     */
    public int code() {
        return code;
    }

    /**
     * Whether this code represents an error ({@code true} for everything except
     * {@link #SUCCESS}).
     */
    public boolean isError() {
        return this != SUCCESS;
    }

    /**
     * Some errors are fatal and invalidate the document. This returns {@code true}
     * for {@link #TAPE_ERROR}, {@link #INCOMPLETE_ARRAY_OR_OBJECT},
     * {@link #OUT_OF_ORDER_ITERATION} and {@link #DEPTH_ERROR}. Once a fatal error
     * is encountered, the on-demand document is no longer valid and processing
     * should stop.
     *
     * <p>Port of {@code simdjson::is_fatal(error_code)}.
     */
    public boolean isFatal() {
        return this == TAPE_ERROR
                || this == INCOMPLETE_ARRAY_OR_OBJECT
                || this == OUT_OF_ORDER_ITERATION
                || this == DEPTH_ERROR;
    }

    /**
     * The human-readable error message associated with this error code.
     *
     * <p>Port of {@code simdjson::error_message(error_code)}; the strings match
     * {@code c++/src/internal/error_tables.cpp}.
     */
    public String errorMessage() {
        return ErrorTables.message(this);
    }

    /**
     * Look up an error code by its numeric value.
     *
     * @return the matching error code, or {@link #UNEXPECTED_ERROR} when the value
     *         does not correspond to any known code (mirrors the C++ deprecated
     *         {@code error_message(int)} bounds handling).
     */
    public static ErrorCode fromCode(int code) {
        for (ErrorCode errorCode : values()) {
            if (errorCode.code == code) {
                return errorCode;
            }
        }
        return UNEXPECTED_ERROR;
    }
}
