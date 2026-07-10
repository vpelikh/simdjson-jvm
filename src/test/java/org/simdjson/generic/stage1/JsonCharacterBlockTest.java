package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;
import org.simdjson.vector.Simd8x64;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Exercises {@link JsonCharacterBlock} (the SIMD classifier). Expected masks are computed
 * by hand: whitespace is {@code space \t \n \r}, operators are {@code , : [ ] { }}.
 */
class JsonCharacterBlockTest {

    /** The block input, left-aligned and space-padded to 64 bytes. */
    private static MemorySegment block(String s) {
        byte[] bytes = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] out = new byte[64];
        Arrays.fill(out, (byte) 0x20);
        System.arraycopy(bytes, 0, out, 0, bytes.length);
        return MemorySegment.ofArray(out);
    }

    @Test
    void classifyFindsOperatorsAndWhitespaceAtKnownPositions() {
        // A doc with operators and whitespace, plus space-padding to 64 bytes (padding is itself
        // whitespace and must be reflected in the masks).
        String doc = "   }  ]  [}  { [ ],}   ";
        MemorySegment padded = block(doc);
        long expectedOp = 0;
        long expectedWs = 0;
        for (int i = 0; i < 64; i++) {
            int c = padded.get(java.lang.foreign.ValueLayout.JAVA_BYTE, i) & 0xff;
            if (c == ',' || c == ':' || c == '[' || c == ']' || c == '{' || c == '}') {
                expectedOp |= 1L << i;
            } else if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                expectedWs |= 1L << i;
            }
        }

        JsonCharacterBlock r = JsonCharacterBlock.classify(Simd8x64.load(padded, 0));
        assertEquals(expectedWs, r.whitespace(), "whitespace");
        assertEquals(expectedOp, r.op(), "op");
        assertEquals(~(expectedOp | expectedWs), r.scalar(), "scalar");
    }

    @Test
    void classifyHandlesAllSixOperators() {
        // "{", "}", "[", "]", ":", "," followed by space padding
        String doc = "{}[],:";
        MemorySegment padded = block(doc);
        long expectedOp = 0;
        long expectedWs = 0;
        for (int i = 0; i < 64; i++) {
            int c = padded.get(java.lang.foreign.ValueLayout.JAVA_BYTE, i) & 0xff;
            if (c == ',' || c == ':' || c == '[' || c == ']' || c == '{' || c == '}') {
                expectedOp |= 1L << i;
            } else if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                expectedWs |= 1L << i;
            }
        }
        JsonCharacterBlock r = JsonCharacterBlock.classify(Simd8x64.load(padded, 0));
        assertEquals(expectedOp, r.op(), "op");
        assertEquals(expectedWs, r.whitespace(), "whitespace");
    }

    @Test
    void classifyTracksWhitespaceAndScalarMasks() {
        String doc = "ab 12\n";
        MemorySegment padded = block(doc);
        long expectedWs = 0;
        long expectedOp = 0;
        for (int i = 0; i < 64; i++) {
            int c = padded.get(java.lang.foreign.ValueLayout.JAVA_BYTE, i) & 0xff;
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                expectedWs |= 1L << i;
            } else if (c == ',' || c == ':' || c == '[' || c == ']' || c == '{' || c == '}') {
                expectedOp |= 1L << i;
            }
        }
        JsonCharacterBlock r = JsonCharacterBlock.classify(Simd8x64.load(padded, 0));
        assertEquals(expectedWs, r.whitespace());
        assertEquals(expectedOp, r.op());
        // Everything else (a,b,1,2) are scalar.
        assertEquals(~(expectedOp | expectedWs), r.scalar());
    }

    @Test
    void classifyForcedArm64Treats0xFFAsOperator() {
        org.simdjson.internal.SimdArchitecture.withOverride(() -> true);
        try {
            // byte 0xFF at lane 2, padded after; arm64's op_table[0]=0xFF sentinel makes it an operator.
            byte[] bytes = new byte[64];
            Arrays.fill(bytes, (byte) 0x20);
            bytes[2] = (byte) 0xff;
            JsonCharacterBlock r = JsonCharacterBlock.classify(Simd8x64.load(MemorySegment.ofArray(bytes), 0));
            assertEquals(1L << 2, r.op(), "arm64 must classify a bare 0xFF byte as an operator");
        } finally {
            org.simdjson.internal.SimdArchitecture.restoreDefault();
        }
    }

    @Test
    void classifyForcedHaswellDoesNotTreat0xFFAsOperator() {
        org.simdjson.internal.SimdArchitecture.withOverride(() -> false);
        try {
            byte[] bytes = new byte[64];
            Arrays.fill(bytes, (byte) 0x20);
            bytes[2] = (byte) 0xff;
            JsonCharacterBlock r = JsonCharacterBlock.classify(Simd8x64.load(MemorySegment.ofArray(bytes), 0));
            assertEquals(0L, r.op() & (1L << 2), "haswell must NOT classify a bare 0xFF byte as an operator");
            // It becomes scalar instead.
            assertEquals(1L << 2, r.scalar() & (1L << 2), "haswell: 0xFF is scalar");
        } finally {
            org.simdjson.internal.SimdArchitecture.restoreDefault();
        }
    }

    @Test
    void classifyBothArchitecturesAgreeOnWhitespaceAndJsonOperators() {
        String doc = "{} [], : x\n";
        byte[] bytes = new byte[64];
        Arrays.fill(bytes, (byte) 0x20);
        byte[] src = doc.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        System.arraycopy(src, 0, bytes, 0, src.length);

        org.simdjson.internal.SimdArchitecture.withOverride(() -> true);
        JsonCharacterBlock arm;
        try {
            arm = JsonCharacterBlock.classify(Simd8x64.load(MemorySegment.ofArray(bytes), 0));
        } finally {
            org.simdjson.internal.SimdArchitecture.restoreDefault();
        }

        org.simdjson.internal.SimdArchitecture.withOverride(() -> false);
        JsonCharacterBlock x86;
        try {
            x86 = JsonCharacterBlock.classify(Simd8x64.load(MemorySegment.ofArray(bytes), 0));
        } finally {
            org.simdjson.internal.SimdArchitecture.restoreDefault();
        }

        // Whitespace and the six JSON operators are identical across kernels; only 0xFF onward differs.
        assertEquals(x86.whitespace(), arm.whitespace(), "whitespace identical across kernels");
        assertEquals(x86.op(), arm.op(), "operator masks identical for valid JSON (no 0xFF)");
    }
}