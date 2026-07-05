package org.simdjson.internal;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Stage1ModeTest {

    @Test
    void allSevenValuesPresentInCppOrder() {
        assertEquals(List.of(
                Stage1Mode.REGULAR,
                Stage1Mode.STREAMING_PARTIAL,
                Stage1Mode.STREAMING_FINAL,
                Stage1Mode.JSON_SEQUENCE_PARTIAL,
                Stage1Mode.JSON_SEQUENCE_FINAL,
                Stage1Mode.COMMA_DELIMITED_PARTIAL,
                Stage1Mode.COMMA_DELIMITED_FINAL), List.of(Stage1Mode.values()));
    }

    @Test
    void isStreamingMatchesCppIsStreaming() {
        assertFalse(Stage1Mode.REGULAR.isStreaming());

        assertTrue(Stage1Mode.STREAMING_PARTIAL.isStreaming());
        assertTrue(Stage1Mode.STREAMING_FINAL.isStreaming());
        assertTrue(Stage1Mode.JSON_SEQUENCE_PARTIAL.isStreaming());
        assertTrue(Stage1Mode.JSON_SEQUENCE_FINAL.isStreaming());
        assertTrue(Stage1Mode.COMMA_DELIMITED_PARTIAL.isStreaming());
        assertTrue(Stage1Mode.COMMA_DELIMITED_FINAL.isStreaming());
    }
}
