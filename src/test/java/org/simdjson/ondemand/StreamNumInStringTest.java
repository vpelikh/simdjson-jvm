package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Validates number-in-string value access for scalar documents in a stream (documents like
 * "42" parsed as numbers-in-strings), in both backends.
 */
class StreamNumInStringTest {

    @Test
    void ondemandNumInStringScalars() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("\"42\"\n\"43\"\n\"44\"\n".getBytes(StandardCharsets.UTF_8));
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.getInt64InString());
            }
            assertEquals(List.of(42L, 43L, 44L), got);
        }
    }

    @Test
    void ondemandNumInStringDouble() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("\"2.5\"\n\"3.5\"\n".getBytes(StandardCharsets.UTF_8));
            List<Double> got = new ArrayList<>();
            for (OnDemandDocument d : stream) {
                got.add(d.getDoubleInString());
            }
            assertEquals(List.of(2.5, 3.5), got);
        }
    }

    // Mirrors upstream in_document_extreme_values from tests/ondemand/
    // ondemand_number_in_string_tests.cpp: root scalars quoted as
    // strings still reach the exact extreme of int64/uint64 in the fixed scratch buffer (which
    // must hold <quote>20 digits<quote>), and one digit more remains a NUMBER_ERROR.

    @Test
    void inDocumentExtremeValues() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(Long.MIN_VALUE, parser.iterate("\"-9223372036854775808\"").getInt64InString());
            assertEquals(-1000000000000000000L, parser.iterate("\"-1000000000000000000\"").getInt64InString());
            assertEquals(Long.parseUnsignedLong("18446744073709551615"),
                    parser.iterate("\"18446744073709551615\"").getUint64InString());
            assertEquals(org.simdjson.ErrorCode.NUMBER_ERROR,
                    assertThrows(org.simdjson.SimdjsonError.class,
                            () -> parser.iterate("\"184467440737095516150\"").getUint64InString()).error());
        }
    }
}
