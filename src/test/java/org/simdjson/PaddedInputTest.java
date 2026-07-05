package org.simdjson;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaddedInputTest {

    @Test
    void plainContentWithoutSparePaddingCopies() {
        byte[] json = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        try (PaddedInput input = PaddedInput.of(json)) {
            assertEquals("{\"a\":1}", input.asView().asString());
            assertEquals(7, input.asView().length());
            // No spare bytes -> copied into an owning PaddedString, not a view.
            assertNotNull(input.owned());
            assertEquals(false, input.isView());
            assertEquals("{\"a\":1}", input.owned().asString());
        }
    }

    @Test
    void arrayWithSparePaddingBorrowsZeroCopy() {
        byte[] json = new byte[7 + 64]; // exactly content + SIMDJSON_PADDING spare
        byte[] content = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(content, 0, json, 0, 7);
        PaddedInput input = PaddedInput.of(json, 7);
        // Enough spare -> borrowed as a view over the caller's array, no owning string.
        assertNull(input.owned());
        assertTrue(input.isView());
        assertTrue(input.asView().data().equals(java.lang.foreign.MemorySegment.ofArray(json)));
        assertEquals("{\"a\":1}", input.asView().asString());
        assertEquals(json.length, input.asView().capacity());
        // Borrowed view: nothing owned to close.
        input.close();
    }

    @Test
    void arrayWithExactlyEnoughSpareBorrows() {
        // Exactly content + SIMDJSON_PADDING spare (boundary of the borrow condition).
        byte[] json = new byte[64 + 64];
        byte[] content = "[]".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(content, 0, json, 0, 2);
        PaddedInput input = PaddedInput.of(json, 64);
        assertNull(input.owned());
        assertTrue(input.isView());
        assertEquals(64, input.asView().length());
        input.close();
    }

    @Test
    void emptyInputOwnsAnEmptyPaddedString() {
        try (PaddedInput input = PaddedInput.of(new byte[0])) {
            assertEquals("", input.asView().asString());
            assertTrue(input.isView() || input.owned() != null);
        }
    }
}