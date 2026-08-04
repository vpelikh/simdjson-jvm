package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StreamEdgeValidationTest {

    @Test
    void documentLargerThanBatchYieldsCapacity() {
        // A single document that cannot fit in the batch must surface CAPACITY.
        try (OnDemandParser parser = new OnDemandParser()) {
            StringBuilder big = new StringBuilder("[");
            for (int i = 0; i < 10000; i++) big.append(i).append(',');
            big.append("0]");
            OnDemandDocumentStream stream = parser.iterateMany(big.toString().getBytes(StandardCharsets.UTF_8), 64);
            SimdjsonError err = assertThrows(SimdjsonError.class, () -> {
                for (OnDemandDocument d : stream) {
                    d.getArray();
                }
            });
            assertEquals(ErrorCode.CAPACITY, err.error());
        }
    }

    @Test
    void commaDelimitedArrayFromByteArray() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String json = "[{\"a\":1},{\"a\":2}]";
            long sum = 0;
            for (OnDemandDocument d : parser.iterateMany(
                    json.getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED_ARRAY)) {
                sum += d.atKey("a").getInt64();
            }
            assertEquals(3L, sum);
        }
    }

    @Test
    void ondemandTruncatedBytesOnCleanStream() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany("1\n2\n3\n".getBytes(StandardCharsets.UTF_8));
            int count = 0;
            for (OnDemandDocument d : stream) { count++; d.getInt64(); }
            assertEquals(3, count);
            assertEquals(0L, stream.truncatedBytes());
        }
    }

    @Test
    void domCommaDelimitedArrayFromByteArray() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            String json = "[{\"a\":1},{\"a\":2}]";
            long sum = 0;
            for (org.simdjson.dom.DomElement d : parser.parseMany(
                    json.getBytes(StandardCharsets.UTF_8), 64, StreamFormat.COMMA_DELIMITED_ARRAY)) {
                sum += d.atKey("a").getInt64();
            }
            assertEquals(3L, sum);
        }
    }

    @Test
    void domDocumentLargerThanBatchYieldsCapacity() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            StringBuilder big = new StringBuilder("[");
            for (int i = 0; i < 10000; i++) big.append(i).append(',');
            big.append("0]");
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(
                    big.toString().getBytes(StandardCharsets.UTF_8), 64);
            SimdjsonError err = assertThrows(SimdjsonError.class, () -> {
                for (org.simdjson.dom.DomElement d : stream) {
                    d.getArray();
                }
            });
            assertEquals(ErrorCode.CAPACITY, err.error());
        }
    }

    @Test
    void domTruncatedBytesOnCleanStream() {
        try (org.simdjson.dom.DomParser parser = new org.simdjson.dom.DomParser()) {
            org.simdjson.dom.DomDocumentStream stream = parser.parseMany(
                    "1\n2\n3\n".getBytes(StandardCharsets.UTF_8));
            int count = 0;
            for (org.simdjson.dom.DomElement d : stream) { count++; d.getInt64(); }
            assertEquals(3, count);
            assertEquals(0L, stream.truncatedBytes());
        }
    }
}
