package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the On-Demand narrow-integer and float getters and for the digit-heavy
 * number paths (four-digit SWAR integer and fraction reads, float first-digit branch).
 */
class OnDemandNarrowNumberTest {

    private static void assertError(ErrorCode expected, Runnable r) {
        SimdjsonError e = assertThrows(SimdjsonError.class, r::run);
        assertEquals(expected, e.error());
    }

    @Test
    void narrowUnsignedGettersRangeCheck() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(255, parser.iterate("255").getUint8());
            assertEquals(0, parser.iterate("0").getUint8());
            assertError(ErrorCode.NUMBER_OUT_OF_RANGE, () -> parser.iterate("256").getUint8());
            assertEquals(65535, parser.iterate("65535").getUint16());
            assertError(ErrorCode.NUMBER_OUT_OF_RANGE, () -> parser.iterate("65536").getUint16());
            assertEquals(
                    Integer.parseUnsignedInt("4294967295"),
                    parser.iterate("4294967295").getUint32());
            assertError(ErrorCode.NUMBER_OUT_OF_RANGE, () -> parser.iterate("4294967296").getUint32());
        }
    }

    @Test
    void narrowSignedGettersRangeCheck() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals((byte) -128, parser.iterate("-128").getInt8());
            assertEquals((byte) 127, parser.iterate("127").getInt8());
            assertError(ErrorCode.NUMBER_OUT_OF_RANGE, () -> parser.iterate("128").getInt8());
            assertError(ErrorCode.NUMBER_OUT_OF_RANGE, () -> parser.iterate("-129").getInt8());
            assertEquals((short) 32767, parser.iterate("32767").getInt16());
            assertEquals((short) -32768, parser.iterate("-32768").getInt16());
            assertError(ErrorCode.NUMBER_OUT_OF_RANGE, () -> parser.iterate("32768").getInt16());
            assertError(ErrorCode.NUMBER_OUT_OF_RANGE, () -> parser.iterate("-32769").getInt16());
        }
    }

    @Test
    void unsignedGetterRejectsNegativeLiteral() {
        // parse_unsigned sees '-' before any digit, so a negative literal is a type error rather
        // than an out-of-range value (mirrors C++).
        try (OnDemandParser parser = new OnDemandParser()) {
            assertError(ErrorCode.INCORRECT_TYPE, () -> parser.iterate("-1").getUint8());
            assertError(ErrorCode.INCORRECT_TYPE, () -> parser.iterate("-1").getUint16());
            assertError(ErrorCode.INCORRECT_TYPE, () -> parser.iterate("-1").getUint32());
        }
    }

    @Test
    void valueGettersOnObjectField() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandObject obj = parser.iterate(
                    "{\"u8\":200,\"i8\":-100,\"u16\":60000,\"i16\":-30000,\"f\":1.5}").getObject();
            assertEquals(200, obj.atKey("u8").getUint8());
            assertEquals((byte) -100, obj.atKey("i8").getInt8());
            assertEquals(60000, obj.atKey("u16").getUint16());
            assertEquals((short) -30000, obj.atKey("i16").getInt16());
            assertEquals(1.5f, obj.atKey("f").getFloat());
            assertEquals(1.5f, obj.atKey("f").getFloat32());
        }
    }

    @Test
    void floatGetter() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(1.5f, parser.iterate("1.5").getFloat());
            assertEquals(3.25f, parser.iterate("3.25").getFloat32());
            assertEquals(-2.5f, parser.iterate("-2.5").getFloat());
            assertEquals(0.1f, parser.iterate("0.1").getFloat());
            assertEquals(0.0f, parser.iterate("0").getFloat());
        }
    }

    @Test
    void floatInStringGetter() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(1.5f, parser.iterate("\"1.5\"").getFloatInString());
            OnDemandObject obj = parser.iterate("{\"f\":\"2.25\"}").getObject();
            assertEquals(2.25f, obj.atKey("f").getFloatInString());
        }
    }

    @Test
    void longDigitRunsParseCorrectly() {
        // Exercises the four-digit SWAR digit path: the value must be exact regardless of
        // how the digits are grouped.
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(1234567890123456789L, parser.iterate("1234567890123456789").getInt64());
            assertEquals(999999999999999999L, parser.iterate("999999999999999999").getInt64());
            assertEquals(100000000000000000L, parser.iterate("100000000000000000").getInt64());
            assertEquals(123456789L, parser.iterate("123456789").getInt64());
            assertEquals(1234567890L, parser.iterate("1234567890").getInt64());
            assertEquals(-1234567890123456789L, parser.iterate("-1234567890123456789").getInt64());
            assertEquals(12345L, parser.iterate("12345").getInt64());
            assertEquals(123L, parser.iterate("123").getInt64());
            assertEquals(12L, parser.iterate("12").getInt64());
        }
    }

    @Test
    void floatDigitRunsParseCorrectly() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(1234567890.5, parser.iterate("1234567890.5").getDouble());
            assertEquals(1234567890.1234567,
                    parser.iterate("1234567890.1234567").getDouble(), 1e-9);
            assertEquals(1.23456789e-10,
                    parser.iterate("1.23456789e-10").getDouble(), 1e-24);
            assertTrue(Double.isFinite(
                    parser.iterate("123456789012345678901234567890.5").getDouble()));
        }
    }

    @Test
    void narrowGettersViaDeserializerReflection() {
        try (OnDemandParser parser = new OnDemandParser()) {
            Small record = parser.iterate("{\"a\":100,\"b\":-3,\"c\":2.5}")
                    .deserialize(StdDeserializer.forClass(Small.class));
            assertEquals((byte) 100, record.a());
            assertEquals((short) -3, record.b());
            assertEquals(2.5f, record.c());
        }
    }

    record Small(byte a, short b, float c) {
    }
}