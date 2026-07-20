package org.simdjson.generic.stage2;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.dom.Document;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.Stage1Mode;
import org.simdjson.vector.DomParserImpl;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Exercises the stage-2 tape machine ({@link JsonIterator} + {@link TapeBuilder}) through
 * the vector backend's {@code stage2}. Verifies that the produced tape matches simdjson's
 * on-disk layout: each entry is an 8-bit type tag in the top byte and a 56-bit payload.
 *
 * <p>For an input document the tape is:
 * <ul>
 *   <li>{@code tape[0]} {@code r}: the root, whose payload is the tape index just past the
 *       last real node;</li>
 *   <li>scopes: {@code [}/{@code {} start entries point "forward" to the index after the
 *       scope, with the shallow element count packed into bits 32..55; the matching
 *       {@code ]}/{@code }} end entries point "backward" to the scope start;</li>
 *   <li>scalars: {@code "} string / {@code l} int64 / {@code u} uint64 / {@code d} double /
 *       {@code t} / {@code f} / {@code n}, with the 64-bit value in the following entry
 *       for {@code l}/{@code u}/{@code d}.</li>
 * </ul>
 */
class TapeBuilderTest {

    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG;

    private static long tag(long entry) {
        return entry >>> 56;
    }

    private static long payload(long entry) {
        return entry & 0xFFFFFFFFL; // low 32 bits: forward/backward index or offset
    }

    private static long countField(long entry) {
        return (entry >>> 32) & 0xFFFFFFL;
    }

    private static long at(Document out, int tapeIndex) {
        return out.tape().get(LONG, tapeIndex * 8L);
    }

    /** Allocate the parser and run stage1+stage2 on the given JSON. */
    private static ErrorCode parse(DomParserImpl parser, Document out, String json) {
        parser.allocate(json.length() + 64, 16);
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        byte[] padded = new byte[b.length + SimdjsonConstants.SIMDJSON_PADDING];
        System.arraycopy(b, 0, padded, 0, b.length);
        ErrorCode e1 = parser.stage1(MemorySegment.ofArray(padded), b.length, Stage1Mode.REGULAR);
        if (e1 != ErrorCode.SUCCESS) {
            return e1;
        }
        return parser.stage2(out);
    }

    @Test
    void emptyObject() {
        try (DomParserImpl parser = new DomParserImpl()) {
            try (Document out = new Document()) {
                out.allocate(64);
                assertEquals(ErrorCode.SUCCESS, parse(parser, out, "{}"));
                // tape[0]=r->4, tape[1]={->3/count0, tape[2]}=->1, tape[3]=r->0
                assertEquals((long) 'r', tag(at(out, 0)));
                assertEquals(4, payload(at(out, 0)));
                assertEquals((long) '{', tag(at(out, 1)));
                assertEquals(3, payload(at(out, 1)));
                assertEquals(0, countField(at(out, 1)));
                assertEquals((long) '}', tag(at(out, 2)));
                assertEquals(1, payload(at(out, 2)));
            }
        }
    }

    @Test
    void objectWithScalarsAndCount() {
        String json = "{\"a\":1,\"b\":true,\"c\":null}";
        try (DomParserImpl parser = new DomParserImpl()) {
            try (Document out = new Document()) {
                out.allocate(128);
                assertEquals(ErrorCode.SUCCESS, parse(parser, out, json));
                // Tape layout (int64/double occupy two entries: a tag and a value):
                //   0  r   root -> 11 (right after '}' at index 9, plus the appended root)
                //   1  {   outer object: forward 10, count 3
                //   2  "   key "a" (string offset)
                //   3  l   1 (int64 value tag)
                //   4      value 1
                //   5  "   key "b"
                //   6  t   true
                //   7  "   key "c"
                //   8  n   null
                //   9  }   -> back to 1
                //  10  r   (root backfill slot)
                assertEquals((long) 'r', tag(at(out, 0)));
                assertEquals(11, payload(at(out, 0)));
                assertEquals((long) '{', tag(at(out, 1)));
                assertEquals(10, payload(at(out, 1)));
                assertEquals(3, countField(at(out, 1)));
                // key/value entries
                assertEquals((long) '"', tag(at(out, 2)));
                assertEquals((long) 'l', tag(at(out, 3)));
                assertEquals(1, out.tape().get(LONG, 4 * 8L));
                assertEquals((long) '"', tag(at(out, 5)));
                assertEquals((long) 't', tag(at(out, 6)));
                assertEquals((long) '"', tag(at(out, 7)));
                assertEquals((long) 'n', tag(at(out, 8)));
                // closing brace
                assertEquals((long) '}', tag(at(out, 9)));
                assertEquals(1, payload(at(out, 9)));
            }
        }
    }

    @Test
    void nestedContainers() {
        String json = "{\"a\":[1,2],\"b\":{\"x\":false}}";
        try (DomParserImpl parser = new DomParserImpl()) {
            try (Document out = new Document()) {
                out.allocate(256);
                assertEquals(ErrorCode.SUCCESS, parse(parser, out, json));
                // Tape layout (tags; int64/double take two entries):
                //   0  r   root -> 16
                //   1  {   outer object: forward 15, count 2
                //   2  "   key "a"
                //   3  [   array: forward 9, count 2
                //   4  l   1 (tag)
                //   5     value 1
                //   6  l   2 (tag)
                //   7     value 2
                //   8  ]   array end -> back to 3
                //   9  "   key "b"
                //  10  {   inner object: forward 14, count 1
                //  11  "   key "x"
                //  12  f   false
                //  13  }   inner end -> back to 10
                //  14  }   outer end -> back to 1
                //  15  r   root backfill slot
                assertEquals((long) 'r', tag(at(out, 0)));
                assertEquals(16, payload(at(out, 0)));
                assertEquals((long) '{', tag(at(out, 1)));
                assertEquals(15, payload(at(out, 1)));
                assertEquals(2, countField(at(out, 1)));
                assertEquals((long) '[', tag(at(out, 3)));
                assertEquals(9, payload(at(out, 3)));
                assertEquals(2, countField(at(out, 3)));
                assertEquals((long) ']', tag(at(out, 8)));
                assertEquals(3, payload(at(out, 8)));
                assertEquals((long) 'l', tag(at(out, 4)));
                assertEquals((long) 'l', tag(at(out, 6)));
                // inner object
                assertEquals((long) '{', tag(at(out, 10)));
                assertEquals(14, payload(at(out, 10)));
                assertEquals(1, countField(at(out, 10)));
                assertEquals((long) 'f', tag(at(out, 12)));
                assertEquals((long) '}', tag(at(out, 13)));
                assertEquals(10, payload(at(out, 13)));
                // root object end
                assertEquals((long) '}', tag(at(out, 14)));
                assertEquals(1, payload(at(out, 14)));
            }
        }
    }

    @Test
    void malformedDocumentsReturnTapeError() {
        // Structural stage-2 failures must return TAPE_ERROR. (Inputs rejected earlier by
        // stage 1, like unclosed strings, are covered by the scanner tests.)
        String[][] cases = {
                {"[1 2]", "missing comma between array values"},
                {"{\"a\" 1}", "missing colon after key"},
                {"{\"a\":1 \"b\":2}", "missing comma between object fields"},
                {"[1,2,]", "trailing comma before array end"},
                {"1 2", "more than one JSON value at root"},
        };
        for (String[] c : cases) {
            try (DomParserImpl parser = new DomParserImpl()) {
                try (Document out = new Document()) {
                    out.allocate(128);
                    ErrorCode err = parse(parser, out, c[0]);
                    assertEquals(ErrorCode.TAPE_ERROR, err,
                            "case [" + c[0] + "] " + c[1] + " -> " + err);
                }
            }
        }
    }

    @Test
    void depthBeyondCapacityReturnsDepthError() {
        // Nesting deeper than maxDepth must return DEPTH_ERROR (C++: "Exceeded max depth").
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            sb.append("[");
        }
        for (int i = 0; i < 40; i++) {
            sb.append("]");
        }
        String json = sb.toString();
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        byte[] padded = new byte[b.length + SimdjsonConstants.SIMDJSON_PADDING];
        System.arraycopy(b, 0, padded, 0, b.length);
        try (DomParserImpl parser = new DomParserImpl()) {
            // Allocate with a small depth limit (8) and enough capacity.
            assertEquals(ErrorCode.SUCCESS, parser.allocate(b.length + 64, 8));
            try (Document out = new Document()) {
                out.allocate(256);
                ErrorCode e1 = parser.stage1(MemorySegment.ofArray(padded), b.length, Stage1Mode.REGULAR);
                if (e1 == ErrorCode.SUCCESS) {
                    assertEquals(ErrorCode.DEPTH_ERROR, parser.stage2(out));
                }
                // Deep nesting may be rejected at stage 1 by the structural scanner; either
                // way it must not be a successful parse. Accept stage1 failure too.
            }
        }
    }

    @Test
    void stringsWrittenToStringBuffer() {
        String json = "{\"a\":\"hello\",\"b\":\"world\"}";
        try (DomParserImpl parser = new DomParserImpl()) {
            try (Document out = new Document()) {
                out.allocate(128);
                assertEquals(ErrorCode.SUCCESS, parse(parser, out, json));
                // Keys and values each become a STRING tape entry pointing at the string buffer.
                // The string buffer layout: for each string, [4-byte LE length][payload][\0].
                // Tape (tags; no two-entry scalars here):
                //   0 r, 1 { (count 2), 2 " (key "a"), 3 " (value "hello"),
                //   4 " (key "b"), 5 " (value "world"), 6 }
                assertEquals((long) '"', tag(at(out, 2)));   // key "a"
                assertEquals((long) '"', tag(at(out, 3)));   // value "hello"
                assertEquals((long) '"', tag(at(out, 4)));   // key "b"
                assertEquals((long) '"', tag(at(out, 5)));   // value "world"
                // First string ("a"): offset 0.
                assertEquals(0, payload(at(out, 2)));
                String first = readString(out, 0);
                assertEquals("a", first);
                // Second string ("hello"): right after the first entry (4 len + 1 + 1 null = 6).
                long helloOffset = payload(at(out, 3));
                assertEquals(6, helloOffset);
                assertEquals("hello", readString(out, helloOffset));
                String second = readString(out, payload(at(out, 5)));
                assertEquals("world", second);
            }
        }
    }

    @Test
    void doubleAndUnsignedWriteTwoEntries() {
        String json = "{\"d\":1.5,\"u\":18446744073709551615}";
        try (DomParserImpl parser = new DomParserImpl()) {
            try (Document out = new Document()) {
                out.allocate(128);
                assertEquals(ErrorCode.SUCCESS, parse(parser, out, json));
                //   0 r, 1 { count 2, 2 " (key "d"), 3 d (tag), 4 [double], 5 " (key "u"),
                //   6 u (tag), 7 [unsigned], 8 }
                assertEquals((long) 'd', tag(at(out, 3)));
                assertEquals(1.5, Double.longBitsToDouble(out.tape().get(LONG, 4 * 8L)), 0.0);
                assertEquals((long) 'u', tag(at(out, 6)));
                long unsigned = out.tape().get(LONG, 7 * 8L);
                assertEquals(0xFFFF_FFFF_FFFF_FFFFL, unsigned);
                assertEquals((long) '}', tag(at(out, 8)));
            }
        }
    }

    @Test
    void rootPrimitives() {
        // A root number (single element) is space-padded by the builder.
        for (String json : new String[]{"42", "true", "false", "null", "\"hi\"", "1.25"}) {
            try (DomParserImpl parser = new DomParserImpl()) {
                try (Document out = new Document()) {
                    out.allocate(64);
                    assertEquals(ErrorCode.SUCCESS, parse(parser, out, json), "json = " + json);
                    // Root primitive: tape[0] = root -> 1 (or 2 for two-entry scalars).
                    long rootPayload = payload(at(out, 0));
                    assertEquals((long) 'r', tag(at(out, 0)));
                    if (json.equals("42")) {
                        assertEquals((long) 'l', tag(at(out, 1)));
                        assertEquals(42, out.tape().get(LONG, 2 * 8L));
                        // Root points just past the appended ROOT slot: l tag + value + appended root = 4.
                        assertEquals(4, rootPayload);
                    } else if (json.equals("true")) {
                        assertEquals((long) 't', tag(at(out, 1)));
                        assertEquals(3, rootPayload);
                    } else if (json.equals("1.25")) {
                        assertEquals((long) 'd', tag(at(out, 1)));
                        assertEquals(1.25, Double.longBitsToDouble(out.tape().get(LONG, 2 * 8L)), 0.0);
                        assertEquals(4, rootPayload);
                    } else if (json.equals("\"hi\"")) {
                        assertEquals((long) '"', tag(at(out, 1)));
                        assertEquals("hi", readString(out, payload(at(out, 1))));
                        assertEquals(3, rootPayload);
                    }
                }
            }
        }
    }

    @Test
    void slowFloatPathParsesLongMantissa() {
        // More than 19 significant digits forces the slow, correctly-rounded (from_chars) path.
        String value = "1.23456789012345678901234567890123e30";
        String json = "{\"x\":" + value + "}";
        try (DomParserImpl parser = new DomParserImpl()) {
            try (Document out = new Document()) {
                out.allocate(128);
                assertEquals(ErrorCode.SUCCESS, parse(parser, out, json));
                //   0 r, 1 {, 2 " key, 3 d tag, 4 [double], 5 }
                assertEquals((long) 'd', tag(at(out, 3)));
                double got = Double.longBitsToDouble(at(out, 4));
                // The exact double for 1.23456789012345678901234567890123e30.
                assertEquals(1.23456789012345678901234567890123e30, got);
            }
        }
    }

    @Test
    void numberAsStringProducesBigIntegerTag() {
        String json = "{" +
                "\"big\":" + "123456789012345678901234567890," + // > 64-bit: bigint
                "\"neg\":-123456789012345678901234567890}";
        try (DomParserImpl parser = new DomParserImpl()) {
            parser.setNumberAsString(true); // store big integers as strings
            try (Document out = new Document()) {
                out.allocate(128);
                assertEquals(ErrorCode.SUCCESS, parse(parser, out, json));
                assertEquals((long) 'Z', tag(at(out, 3))); // bigint tag
                assertEquals("123456789012345678901234567890",
                        readString(out, payload(at(out, 3))));
                assertEquals((long) 'Z', tag(at(out, 5))); // neg bigint tag
                assertEquals("-123456789012345678901234567890",
                        readString(out, payload(at(out, 5))));
            }
        }
    }

    @Test
    void unpaddedNumberNearEndUsesSpacePaddedCopy() {
        // A long-mantissa float whose digits run to within SIMDJSON_PADDING of len triggers the
        // UNPADDED copy in visit_number (mirroring C++). Parsing must still be correct even
        // though the numeric token reaches the end of the unpadded buffer.
        String json = "{\"a\":3.141592653589793238462643383279}";
        DomParserImpl parser = new DomParserImpl();
        try {
            parser.setUnpadded(true); // mark the buffer as not padded past len
            byte[] b = json.getBytes(StandardCharsets.UTF_8);
            byte[] padded = new byte[b.length + SimdjsonConstants.SIMDJSON_PADDING];
            System.arraycopy(b, 0, padded, 0, b.length); // content followed by zeros
            assertEquals(ErrorCode.SUCCESS, parser.allocate(b.length + 64, 16));
            assertEquals(ErrorCode.SUCCESS, parser.stage1(MemorySegment.ofArray(padded), b.length, Stage1Mode.REGULAR));
            try (Document out = new Document()) {
                out.allocate(256);
                assertEquals(ErrorCode.SUCCESS, parser.stage2(out));
                //   0 r, 1 {, 2 ", 3 d tag, 4 [double], 5 }
                assertEquals((long) 'd', tag(at(out, 3)));
                double got = Double.longBitsToDouble(at(out, 4));
                assertEquals(3.141592653589793238462643383279, got);
            }
        } finally {
            parser.close();
        }
    }

    @Test
    void unpaddedStringNearEndUsesSafeParser() {
        // A string ending at the very end of an unpadded buffer exercises parse_string_safe: the
        // closing quote is within the final SIMDJSON_PADDING bytes, so the bounds-safe path copies
        // the tail into a space-padded scratch instead of reading past len.
        String json = "{\"a\":\"caf\u00e9 \\u4e2d\\u6587\"}";
        DomParserImpl parser = new DomParserImpl();
        try {
            parser.setUnpadded(true);
            byte[] b = json.getBytes(StandardCharsets.UTF_8);
            byte[] padded = new byte[b.length + SimdjsonConstants.SIMDJSON_PADDING];
            System.arraycopy(b, 0, padded, 0, b.length);
            assertEquals(ErrorCode.SUCCESS, parser.allocate(b.length + 64, 16));
            // The buffer is padded (so stage 1 scans safely) but the string ends within the
            // final SIMDJSON_PADDING bytes of len, and unpadded=true routes visit_string through
            // the bounds-safe parse_string_safe.
            assertEquals(ErrorCode.SUCCESS, parser.stage1(MemorySegment.ofArray(padded), b.length, Stage1Mode.REGULAR));
            try (Document out = new Document()) {
                out.allocate(256);
                assertEquals(ErrorCode.SUCCESS, parser.stage2(out));
                // Value string ("café 中文") at tape index 3 (key at 2).
                assertEquals((long) '"', tag(at(out, 3)));
                assertEquals("café \u4e2d\u6587", readString(out, payload(at(out, 3))));
            }
        } finally {
            parser.close();
        }
    }

    /** Read a string out of the string buffer at an offset (4-byte LE length + payload). */
    private static String readString(Document out, long offset) {
        MemorySegment sb = out.stringBuf();
        int len = (sb.get(ValueLayout.JAVA_BYTE, offset) & 0xff)
                | ((sb.get(ValueLayout.JAVA_BYTE, offset + 1) & 0xff) << 8)
                | ((sb.get(ValueLayout.JAVA_BYTE, offset + 2) & 0xff) << 16)
                | ((sb.get(ValueLayout.JAVA_BYTE, offset + 3) & 0xff) << 24);
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) {
            b[i] = sb.get(ValueLayout.JAVA_BYTE, offset + 4 + i);
        }
        return new String(b, StandardCharsets.UTF_8);
    }
}