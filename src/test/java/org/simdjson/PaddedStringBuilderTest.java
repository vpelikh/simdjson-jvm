package org.simdjson;

import org.junit.jupiter.api.Test;
import org.simdjson.internal.SimdjsonConstants;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaddedStringBuilderTest {

    @Test
    void appendAndBuild() {
        try (PaddedStringBuilder builder = new PaddedStringBuilder()) {
            assertTrue(builder.append("{\"a\":1}".getBytes(StandardCharsets.UTF_8), 7));
            assertEquals(7, builder.length());
            try (PaddedString built = builder.build()) {
                assertEquals("{\"a\":1}", built.asString());
            }
            // build() does not consume the builder.
            assertEquals(7, builder.length());
        }
    }

    @Test
    void appendMultipleChunks() {
        try (PaddedStringBuilder builder = new PaddedStringBuilder(4)) {
            builder.append("hello".getBytes(StandardCharsets.UTF_8), 5);
            builder.append(" world".getBytes(StandardCharsets.UTF_8), 6);
            assertTrue(builder.capacity() >= 11);
            try (PaddedString built = builder.build()) {
                assertEquals("hello world", built.asString());
            }
        }
    }

    @Test
    void convertTransfersOwnership() {
        PaddedString converted;
        try (PaddedStringBuilder builder = new PaddedStringBuilder()) {
            builder.append("data".getBytes(StandardCharsets.UTF_8), 4);
            converted = builder.convert();
            // convert() empties the builder.
            assertEquals(0, builder.length());
            // Closing the builder after convert must be a no-op (ownership moved).
            builder.close();
        }
        // The converted string still owns the (transferred) native buffer.
        try (PaddedString p = converted) {
            assertEquals("data", p.asString());
        }
    }

    @Test
    void paddingIsZeroedInBuild() {
        try (PaddedStringBuilder builder = new PaddedStringBuilder()) {
            builder.append("{}".getBytes(StandardCharsets.UTF_8), 2);
            try (PaddedString built = builder.build()) {
                assertEquals(SimdjsonConstants.SIMDJSON_PADDING, built.capacity() - built.length());
                for (int i = built.length(); i < built.capacity(); i++) {
                    assertEquals(0, built.get(i));
                }
            }
        }
    }

    @Test
    void appendZeroLengthIsNoop() {
        try (PaddedStringBuilder builder = new PaddedStringBuilder()) {
            assertTrue(builder.append(new byte[0], 0));
            assertEquals(0, builder.length());
            assertEquals("", builder.build().asString());
        }
    }

    @Test
    void buildsNativeSegments() {
        try (PaddedStringBuilder builder = new PaddedStringBuilder(8)) {
            builder.append("abc".getBytes(StandardCharsets.UTF_8), 3);
            assertTrue(builder.build().data().isNative());
        }
    }
}