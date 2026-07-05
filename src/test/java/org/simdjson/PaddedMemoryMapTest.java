package org.simdjson;

import org.junit.jupiter.api.Test;
import org.simdjson.internal.SimdjsonConstants;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaddedMemoryMapTest {

    @Test
    void mapsFileWithZeroPadding() throws Exception {
        Path temp = Files.createTempFile("pmm", ".json");
        try {
            Files.write(temp, "{\"k\":\"v\"}".getBytes(StandardCharsets.UTF_8));
            try (PaddedMemoryMap map = new PaddedMemoryMap(temp)) {
                assertTrue(map.isValid());
                assertEquals(9, map.size());
                assertEquals(9 + SimdjsonConstants.SIMDJSON_PADDING, map.capacity());
                assertEquals("{\"k\":\"v\"}", map.view().asString());
                // Padding is zeroed.
                for (int i = map.size(); i < map.capacity(); i++) {
                    assertEquals(0, map.get(i));
                }
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Test
    void missingFileIsInvalid() {
        try (PaddedMemoryMap map = new PaddedMemoryMap(Path.of("/no/such/file-xyz"))) {
            assertFalse(map.isValid());
            assertEquals(0, map.view().length());
        }
    }

    @Test
    void emptyFileIsValidButEmpty() throws Exception {
        Path temp = Files.createTempFile("pdd", ".json");
        try {
            Files.write(temp, new byte[0]);
            try (PaddedMemoryMap map = new PaddedMemoryMap(temp)) {
                assertTrue(map.isValid());
                assertEquals(0, map.size());
                assertEquals(0, map.view().length());
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}