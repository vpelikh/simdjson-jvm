package org.simdjson.dom;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tests for {@link DomParser#parseUnpadded(byte[], int, int)}: parsing a buffer that is not
 * padded and is not copied, with bounds-safe stage 2 (port of {@code parser::parse_unpadded}).
 */
class ParseUnpaddedTest {

    private static final String DOC =
            "{\"a\":[1,2,3],\"b\":{\"c\":true,\"d\":null},\"e\":\"str\\u00e9\\n\",\"f\":-1.5e3,\"g\":18446744073709551615}";

    private static String roundTrip(DomParser p, byte[] b) {
        return p.parse(b, b.length).toJsonString();
    }

    private static String roundTripUnpadded(DomParser p, byte[] b) {
        return p.parseUnpadded(b).toJsonString();
    }

    @Test
    void matchesPaddedParseForUnpaddedInput() {
        byte[] exact = DOC.getBytes(StandardCharsets.UTF_8);
        try (DomParser padded = new DomParser(1 << 20);
             DomParser unpadded = new DomParser(1 << 20)) {
            assertEquals(roundTrip(padded, exact), roundTripUnpadded(unpadded, exact));
        }
    }

    @Test
    void parsesUnpaddedRangeInsideALargerBuffer() {
        byte[] inner = DOC.getBytes(StandardCharsets.UTF_8);
        byte[] big = new byte[inner.length + 37];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i & 0xff); // junk around the JSON
        }
        System.arraycopy(inner, 0, big, 11, inner.length);
        try (DomParser padded = new DomParser(1 << 20);
             DomParser unpadded = new DomParser(1 << 20)) {
            assertEquals(roundTrip(padded, inner), unpadded.parseUnpadded(big, 11, inner.length).toJsonString());
        }
    }

    @Test
    void scalarsAndStringsNearEndOfUnpaddedBuffer() {
        // A bare scalar or string at the very end has no padding bytes after it. Compare against
        // the padded parse of the same input rather than a literal (the serializer canonicalizes
        // numbers, e.g. -1.25e10 -> -1.25E10).
        for (String doc : new String[]{"1234", "-1.25e10", "\"a\\u00e9b\\n\"", "true", "null", "[]", "{}"}) {
            byte[] exact = doc.getBytes(StandardCharsets.UTF_8);
            try (DomParser padded = new DomParser(1 << 20);
                 DomParser unpadded = new DomParser(1 << 20)) {
                assertEquals(padded.parse(exact, exact.length).toJsonString(),
                        unpadded.parseUnpadded(exact).toJsonString());
            }
        }
    }

    @Test
    void outOfRangeThrows() {
        byte[] buf = DOC.getBytes(StandardCharsets.UTF_8);
        try (DomParser parser = new DomParser(1 << 20)) {
            assertThrows(IndexOutOfBoundsException.class, () -> parser.parseUnpadded(buf, -1, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> parser.parseUnpadded(buf, 0, buf.length + 1));
            assertThrows(IndexOutOfBoundsException.class, () -> parser.parseUnpadded(buf, buf.length, 1));
        }
    }

    @Test
    void paddedParseStillWorksAfterUnpaddedParse() {
        byte[] exact = DOC.getBytes(StandardCharsets.UTF_8);
        byte[] padded = new byte[exact.length + 64];
        System.arraycopy(exact, 0, padded, 0, exact.length);
        try (DomParser parser = new DomParser(1 << 20)) {
            String viaUnpadded = parser.parseUnpadded(exact).toJsonString();
            // The unpadded flag must be restored, so a subsequent padded parse uses the fast path
            // and yields the same result.
            String viaPadded = parser.parse(padded, 0, exact.length, false).toJsonString();
            assertEquals(viaUnpadded, viaPadded);
            assertEquals(viaUnpadded, parser.parseUnpadded(exact).toJsonString());
        }
    }

    @Test
    void matchesOnCorpusWhenAvailable() throws Exception {
        Path corpus = Path.of("c++", "jsonexamples", "citm_catalog.json");
        if (!Files.isReadable(corpus)) {
            return; // corpus submodule not present; covered by CorpusPresenceTest
        }
        byte[] bytes = Files.readAllBytes(corpus);
        byte[] exact = new byte[bytes.length];
        System.arraycopy(bytes, 0, exact, 0, bytes.length);
        try (DomParser padded = new DomParser(bytes.length + 64);
             DomParser unpadded = new DomParser(bytes.length + 64)) {
            assertEquals(roundTrip(padded, bytes), roundTripUnpadded(unpadded, exact));
        }
    }
}