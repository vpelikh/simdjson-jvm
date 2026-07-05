package org.simdjson.internal;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ErrorTablesTest {

    @Test
    void tableHasOneEntryPerErrorCodeExceptPlaceholder() {
        // The C++ error_codes[] table has one entry per actual error code; the
        // NUM_ERROR_CODES placeholder (a marker for the end of the enum, value 33)
        // is not a member of the table.
        assertEquals(ErrorCode.values().length - 1, ErrorTables.errorCodes().length);
    }

    @Test
    void entriesAreAlignedWithEnumOrder() {
        ErrorTables.ErrorCodeInfo[] entries = ErrorTables.errorCodes();
        ErrorCode[] enumValues = ErrorCode.values();
        // First 33 enum values (SUCCESS..OUT_OF_CAPACITY) map 1:1 onto the table.
        for (int i = 0; i < entries.length; i++) {
            assertSame(enumValues[i], entries[i].code(), "entry " + i);
            assertNotNull(entries[i].message());
        }
    }

    @Test
    void everyRealCodeHasAMessageViaTable() {
        for (ErrorCode errorCode : ErrorCode.values()) {
            if (errorCode == ErrorCode.NUM_ERROR_CODES) {
                continue; // placeholder marker, not a real code
            }
            assertEquals(errorCode.errorMessage(), ErrorTables.message(errorCode));
        }
    }

    @Test
    void messageForUnknownCodeFallsBackToUnexpectedError() {
        assertEquals(ErrorCode.UNEXPECTED_ERROR.errorMessage(), ErrorTables.message(null));
    }

    @Test
    void messageTableIsDefensivelyCopied() {
        ErrorTables.ErrorCodeInfo[] first = ErrorTables.errorCodes();
        ErrorTables.ErrorCodeInfo[] second = ErrorTables.errorCodes();
        first[0] = null;
        assertEquals(ErrorCode.SUCCESS, second[0].code());
    }
}