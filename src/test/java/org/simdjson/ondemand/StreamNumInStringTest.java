package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
