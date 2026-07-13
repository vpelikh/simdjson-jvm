package org.simdjson.generic;

import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link AtomParsing} (true / false / null recognition), including the requirement that
 * the byte following an atom be structural or whitespace (so {@code truex} is rejected).
 */
class AtomParsingTest {

    private MemorySegment seg(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        MemorySegment m = Arena.ofShared().allocate(b.length + 64);
        MemorySegment.copy(MemorySegment.ofArray(b), 0, m, 0, b.length);
        return m;
    }

    @Test
    void recognizesTrue() {
        assertTrue(AtomParsing.isValidTrueAtom(seg("true "), 0));
        assertTrue(AtomParsing.isValidTrueAtom(seg("true,"), 0));
        assertTrue(AtomParsing.isValidTrueAtom(seg("true]"), 0));
        assertFalse(AtomParsing.isValidTrueAtom(seg("truex"), 0), "truex must be rejected");
        assertFalse(AtomParsing.isValidTrueAtom(seg("tru"), 0));
    }

    @Test
    void recognizesFalse() {
        assertTrue(AtomParsing.isValidFalseAtom(seg("false "), 0));
        assertTrue(AtomParsing.isValidFalseAtom(seg("false,"), 0));
        assertFalse(AtomParsing.isValidFalseAtom(seg("falsex"), 0), "falsex must be rejected");
        assertFalse(AtomParsing.isValidFalseAtom(seg("fals"), 0));
    }

    @Test
    void recognizesNull() {
        assertTrue(AtomParsing.isValidNullAtom(seg("null "), 0));
        assertTrue(AtomParsing.isValidNullAtom(seg("null}"), 0));
        assertFalse(AtomParsing.isValidNullAtom(seg("nullx"), 0), "nullx must be rejected");
        assertFalse(AtomParsing.isValidNullAtom(seg("nul"), 0));
    }

    @Test
    void falseAtOffset() {
        // "false" inside a larger buffer at offset 2
        byte[] b = "  false,".getBytes(StandardCharsets.UTF_8);
        MemorySegment m = Arena.ofShared().allocate(b.length + 64);
        MemorySegment.copy(MemorySegment.ofArray(b), 0, m, 0, b.length);
        assertTrue(AtomParsing.isValidFalseAtom(m, 2));
    }
}