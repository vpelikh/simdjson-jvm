package org.simdjson.internal;

import org.simdjson.ErrorCode;

/**
 * The error message table for {@link ErrorCode}.
 *
 * <p>Port of {@code c++/src/internal/error_tables.cpp}: each entry pairs an error
 * code with its human-readable message, and the array is indexed by the numeric
 * code value. The {@link ErrorCode} enum guarantees the association, while this
 * table keeps the C++ message strings in one place.
 */
public final class ErrorTables {

    /** A code/message pair, mirroring C++ {@code internal::error_code_info}. */
    public record ErrorCodeInfo(ErrorCode code, String message) {
        public ErrorCodeInfo {
            if (code == null) {
                throw new NullPointerException("code");
            }
            if (message == null) {
                throw new NullPointerException("message");
            }
        }
    }

    /**
     * The error messages, indexed by {@link ErrorCode#code()}. The strings are
     * exact ports of {@code c++/src/internal/error_tables.cpp}.
     */
    private static final ErrorCodeInfo[] ERROR_CODES = {
            new ErrorCodeInfo(ErrorCode.SUCCESS, "SUCCESS: No error"),
            new ErrorCodeInfo(ErrorCode.CAPACITY, "CAPACITY: This parser can't support a document that big"),
            new ErrorCodeInfo(ErrorCode.MEMALLOC, "MEMALLOC: Error allocating memory, we're most likely out of memory"),
            new ErrorCodeInfo(ErrorCode.TAPE_ERROR, "TAPE_ERROR: The JSON document has an improper structure: missing or superfluous commas, braces, missing keys, etc.  This is a fatal and unrecoverable error."),
            new ErrorCodeInfo(ErrorCode.DEPTH_ERROR, "DEPTH_ERROR: The JSON document was too deep (too many nested objects and arrays)"),
            new ErrorCodeInfo(ErrorCode.STRING_ERROR, "STRING_ERROR: Problem while parsing a string"),
            new ErrorCodeInfo(ErrorCode.T_ATOM_ERROR, "T_ATOM_ERROR: Problem while parsing an atom starting with the letter 't'"),
            new ErrorCodeInfo(ErrorCode.F_ATOM_ERROR, "F_ATOM_ERROR: Problem while parsing an atom starting with the letter 'f'"),
            new ErrorCodeInfo(ErrorCode.N_ATOM_ERROR, "N_ATOM_ERROR: Problem while parsing an atom starting with the letter 'n'"),
            new ErrorCodeInfo(ErrorCode.NUMBER_ERROR, "NUMBER_ERROR: Problem while parsing a number"),
            new ErrorCodeInfo(ErrorCode.BIGINT_ERROR, "BIGINT_ERROR: Big integer value that cannot be represented using 64 bits"),
            new ErrorCodeInfo(ErrorCode.UTF8_ERROR, "UTF8_ERROR: The input is not valid UTF-8"),
            new ErrorCodeInfo(ErrorCode.UNINITIALIZED, "UNINITIALIZED: Uninitialized"),
            new ErrorCodeInfo(ErrorCode.EMPTY, "EMPTY: no JSON found"),
            new ErrorCodeInfo(ErrorCode.UNESCAPED_CHARS, "UNESCAPED_CHARS: Within strings, some characters must be escaped, we found unescaped characters"),
            new ErrorCodeInfo(ErrorCode.UNCLOSED_STRING, "UNCLOSED_STRING: A string is opened, but never closed."),
            new ErrorCodeInfo(ErrorCode.UNSUPPORTED_ARCHITECTURE, "UNSUPPORTED_ARCHITECTURE: simdjson does not have an implementation supported by this CPU architecture. Please report this error to the core team as it should never happen."),
            new ErrorCodeInfo(ErrorCode.INCORRECT_TYPE, "INCORRECT_TYPE: The JSON element does not have the requested type."),
            new ErrorCodeInfo(ErrorCode.NUMBER_OUT_OF_RANGE, "NUMBER_OUT_OF_RANGE: The JSON number is too large or too small to fit within the requested type."),
            new ErrorCodeInfo(ErrorCode.INDEX_OUT_OF_BOUNDS, "INDEX_OUT_OF_BOUNDS: Attempted to access an element of a JSON array that is beyond its length."),
            new ErrorCodeInfo(ErrorCode.NO_SUCH_FIELD, "NO_SUCH_FIELD: The JSON field referenced does not exist in this object."),
            new ErrorCodeInfo(ErrorCode.IO_ERROR, "IO_ERROR: Error reading the file."),
            new ErrorCodeInfo(ErrorCode.INVALID_JSON_POINTER, "INVALID_JSON_POINTER: Invalid JSON pointer syntax."),
            new ErrorCodeInfo(ErrorCode.INVALID_URI_FRAGMENT, "INVALID_URI_FRAGMENT: Invalid URI fragment syntax."),
            new ErrorCodeInfo(ErrorCode.UNEXPECTED_ERROR, "UNEXPECTED_ERROR: Unexpected error, consider reporting this problem as you may have found a bug in simdjson"),
            new ErrorCodeInfo(ErrorCode.PARSER_IN_USE, "PARSER_IN_USE: Cannot parse a new document while a document is still in use."),
            new ErrorCodeInfo(ErrorCode.OUT_OF_ORDER_ITERATION, "OUT_OF_ORDER_ITERATION: Objects and arrays can only be iterated when they are first encountered."),
            new ErrorCodeInfo(ErrorCode.INSUFFICIENT_PADDING, "INSUFFICIENT_PADDING: simdjson requires the input JSON string to have at least SIMDJSON_PADDING extra bytes allocated, beyond the string's length. Consider using the simdjson::padded_string class if needed."),
            new ErrorCodeInfo(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT, "INCOMPLETE_ARRAY_OR_OBJECT: JSON document ended early in the middle of an object or array. This is a fatal and unrecoverable error."),
            new ErrorCodeInfo(ErrorCode.SCALAR_DOCUMENT_AS_VALUE, "SCALAR_DOCUMENT_AS_VALUE: A JSON document made of a scalar (number, Boolean, null or string) is treated as a value. Use get_bool(), get_double(), etc. on the document instead. "),
            new ErrorCodeInfo(ErrorCode.OUT_OF_BOUNDS, "OUT_OF_BOUNDS: Attempt to access location outside of document."),
            new ErrorCodeInfo(ErrorCode.TRAILING_CONTENT, "TRAILING_CONTENT: Unexpected trailing content in the JSON input."),
            new ErrorCodeInfo(ErrorCode.OUT_OF_CAPACITY, "OUT_OF_CAPACITY: The capacity was exceeded, we cannot allocate enough memory."),
            new ErrorCodeInfo(ErrorCode.UNKNOWN_FIELD, "UNKNOWN_FIELD: The JSON object has a field that does not map to any member of the target type (deny_unknown_fields)."),
    };

    private ErrorTables() {
        // no instantiation
    }

    /**
     * A defensive copy of the full error table, indexed by {@link ErrorCode#code()}.
     */
    public static ErrorCodeInfo[] errorCodes() {
        return ERROR_CODES.clone();
    }

    /**
     * The message for the given error code.
     *
     * <p>Port of {@code simdjson::error_message(error_code)}. A {@code null} code
     * or an out-of-range code falls back to the {@link ErrorCode#UNEXPECTED_ERROR}
     * message, mirroring the C++ deprecated {@code error_message(int)} bounds check.
     */
    public static String message(ErrorCode code) {
        if (code == null) {
            return ERROR_CODES[ErrorCode.UNEXPECTED_ERROR.code()].message();
        }
        int index = code.code();
        if (index < 0 || index >= ERROR_CODES.length) {
            return ERROR_CODES[ErrorCode.UNEXPECTED_ERROR.code()].message();
        }
        return ERROR_CODES[index].message();
    }
}
