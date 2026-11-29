package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins that the record separator is trimmed only for documents taken from a stream,
 * mirroring {@code number_tests.root_number_rs_outside_stream} from
 * tests/ondemand/ondemand_number_tests.cpp: outside a document stream a record separator is not
 * a separator at all — some kernels keep it inside the scalar token, so copy_to_buffer must NOT
 * drop it and every root-number getter has to reject the input. Inside a stream the trimming
 * still applies, which the paired positive case holds.
 */
class OnDemandRootNumberRsTest {

    private static String[] rsInputs() {
        return new String[]{"1\u001e", "-12\u001e ", "1.5\u001e", "7\u001e\u001e"};
    }

    @Test
    void rootNumbersRejectRecordSeparatorsOutsideStreams() {
        for (String input : rsInputs()) {
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(input);
                assertThrows(SimdjsonError.class, doc::getInt64, () -> input + " as int64");
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(input);
                assertThrows(SimdjsonError.class, doc::getUint64, () -> input + " as uint64");
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(input);
                assertThrows(SimdjsonError.class, doc::getDouble, () -> input + " as double");
            }
            try (OnDemandParser parser = new OnDemandParser()) {
                OnDemandDocument doc = parser.iterate(input);
                assertThrows(SimdjsonError.class, doc::getNumber, () -> input + " as number");
            }
        }
    }

    @Test
    void streamRecordsStillTrimTheirSeparators() {
        // json_sequence: the leading RS delimits records and stage 1 omits the inner ones, so the
        // root span of "1" can still carry a trailing RS — legal there, kept legal by the
        // stream-only gate that trims separators only inside stream documents.
        byte[] seq = "\u001e1\u001e".getBytes(StandardCharsets.UTF_8);
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(seq, seq.length,
                    StreamFormat.JSON_SEQUENCE);
            int seen = 0;
            long value = 0;
            for (OnDemandDocument doc : stream) {
                value = doc.getInt64();
                seen++;
            }
            assertEquals(1, seen);
            assertEquals(1L, value);
        }
        // Comma-delimited batch keeps working the same way.
        byte[] commas = "42,7,".getBytes(StandardCharsets.UTF_8);
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(commas, commas.length,
                    StreamFormat.COMMA_DELIMITED);
            long total = 0;
            for (OnDemandDocument doc : stream) {
                total += doc.getInt64();
            }
            assertEquals(49L, total);
        }
    }
}
