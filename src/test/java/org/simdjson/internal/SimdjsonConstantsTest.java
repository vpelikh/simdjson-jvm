package org.simdjson.internal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimdjsonConstantsTest {

    @Test
    void paddingAndDepthMatchCppDefaults() {
        assertEquals(64, SimdjsonConstants.SIMDJSON_PADDING);
        assertEquals(1024, SimdjsonConstants.DEFAULT_MAX_DEPTH);
    }

    @Test
    void maxSizeMatchesCppBaseH() {
        assertEquals(0xFFFFFFFFL, SimdjsonConstants.SIMDJSON_MAXSIZE_BYTES);
        assertEquals(0xFFFFFFFFL / 2, SimdjsonConstants.SIMDJSON_MAX_DEPTH);
    }

    @Test
    void commonDefsFlagsMatchCppDefaults() {
        assertTrue(SimdjsonConstants.SIMDJSON_UTF8VALIDATION);
        assertFalse(SimdjsonConstants.SIMDJSON_ENABLE_NAN_INF);
        assertTrue(SimdjsonConstants.SIMDJSON_AVX512_ALLOWED);
    }
}
