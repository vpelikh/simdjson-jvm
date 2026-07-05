package org.simdjson;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorCodeTest {

    @Test
    void allCodesAreReadableAndSequential() {
        ErrorCode[] values = ErrorCode.values();
        assertEquals(35, values.length);
        for (int i = 0; i < values.length; i++) {
            assertEquals(i, values[i].code(), "code() for " + values[i]);
        }
        assertEquals(values.length - 1, ErrorCode.NUM_ERROR_CODES.code());
    }

    /**
     * The numeric values must match the upstream C++ {@code error_code} enum exactly, including
     * the {@code UNKNOWN_FIELD} code added for the serde-style annotations work.
     */
    @Test
    void numericValuesMatchUpstreamEnum() {
        assertEquals(10, ErrorCode.BIGINT_ERROR.code());
        assertEquals(11, ErrorCode.UTF8_ERROR.code());
        assertEquals(32, ErrorCode.OUT_OF_CAPACITY.code());
        assertEquals(33, ErrorCode.UNKNOWN_FIELD.code());
        assertEquals(34, ErrorCode.NUM_ERROR_CODES.code());
    }

    @Test
    void fromCodeRoundTrips() {
        for (ErrorCode errorCode : ErrorCode.values()) {
            assertEquals(errorCode, ErrorCode.fromCode(errorCode.code()));
        }
    }

    @Test
    void fromCodeFallsBackToUnexpectedErrorForUnknownCodes() {
        assertEquals(ErrorCode.UNEXPECTED_ERROR, ErrorCode.fromCode(-1));
        assertEquals(ErrorCode.UNEXPECTED_ERROR, ErrorCode.fromCode(1000));
    }

    @Test
    void isErrorMatchesCpp() {
        assertFalse(ErrorCode.SUCCESS.isError());
        assertTrue(ErrorCode.CAPACITY.isError());
        assertTrue(ErrorCode.MEMALLOC.isError());
        assertTrue(ErrorCode.INCORRECT_TYPE.isError());
        assertTrue(ErrorCode.NUM_ERROR_CODES.isError());
    }

    @Test
    void isFatalMatchesCppIsFatal() {
        assertTrue(ErrorCode.TAPE_ERROR.isFatal());
        assertTrue(ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT.isFatal());
        assertTrue(ErrorCode.OUT_OF_ORDER_ITERATION.isFatal());
        assertTrue(ErrorCode.DEPTH_ERROR.isFatal());

        assertFalse(ErrorCode.SUCCESS.isFatal());
        assertFalse(ErrorCode.CAPACITY.isFatal());
        assertFalse(ErrorCode.NUMBER_ERROR.isFatal());
        assertFalse(ErrorCode.UTF8_ERROR.isFatal());
        assertFalse(ErrorCode.UNEXPECTED_ERROR.isFatal());
    }

    @Test
    void errorMessagesMatchCppErrorTables() {
        assertEquals("SUCCESS: No error", ErrorCode.SUCCESS.errorMessage());
        assertEquals("CAPACITY: This parser can't support a document that big", ErrorCode.CAPACITY.errorMessage());
        assertEquals("MEMALLOC: Error allocating memory, we're most likely out of memory", ErrorCode.MEMALLOC.errorMessage());
        assertEquals("NUMBER_ERROR: Problem while parsing a number", ErrorCode.NUMBER_ERROR.errorMessage());
        assertEquals("BIGINT_ERROR: Big integer value that cannot be represented using 64 bits", ErrorCode.BIGINT_ERROR.errorMessage());
        assertEquals("IO_ERROR: Error reading the file.", ErrorCode.IO_ERROR.errorMessage());
        assertEquals("INSUFFICIENT_PADDING: simdjson requires the input JSON string to have at least SIMDJSON_PADDING extra bytes allocated, beyond the string's length. Consider using the simdjson::padded_string class if needed.", ErrorCode.INSUFFICIENT_PADDING.errorMessage());
        assertEquals("INCOMPLETE_ARRAY_OR_OBJECT: JSON document ended early in the middle of an object or array. This is a fatal and unrecoverable error.", ErrorCode.INCOMPLETE_ARRAY_OR_OBJECT.errorMessage());
        assertEquals("TRAILING_CONTENT: Unexpected trailing content in the JSON input.", ErrorCode.TRAILING_CONTENT.errorMessage());
        assertEquals("OUT_OF_CAPACITY: The capacity was exceeded, we cannot allocate enough memory.", ErrorCode.OUT_OF_CAPACITY.errorMessage());
    }

    @Test
    void everyCodeHasANonEmptyMessage() {
        for (ErrorCode errorCode : ErrorCode.values()) {
            assertNotNull(errorCode.errorMessage());
            assertFalse(errorCode.errorMessage().isEmpty(), "message for " + errorCode);
        }
    }
}
