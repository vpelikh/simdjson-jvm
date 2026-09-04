package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.simdjson.StreamFormat;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandDocumentStream;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.StdDeserializer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cross-backend acceptance test: typed (de)serialization through the document-stream
 * ({@code iterate_many}) integration boundary (issue #6, dependency of #11). Each NDJSON line is
 * deserialized with the same reflected {@link StdDeserializer} used for whole documents.
 */
class TypedStreamAcceptanceTest {

    private static Path corpusDir() {
        return Path.of("c++", "jsonexamples");
    }

    private static boolean corpusAvailable() {
        return Files.isDirectory(corpusDir());
    }

    /**
     * Each line is a JSON array {@code [header..., values...]}; the first line is the header. We
     * deserialize each line to {@code List<String>}, which exercises the collection path per record.
     */
    @Test
    @EnabledIf("corpusAvailable")
    void ndjsonLinesDeserializeAsTypedCollections() throws IOException {
        byte[] raw = Files.readAllBytes(corpusDir().resolve("amazon_cellphones.ndjson"));
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(raw, 1 << 20, StreamFormat.NEWLINE_DELIMITED);
            // Each row is a JSON array; deserialize it as a typed List whose elements are the raw
            // JSON of each column (an Object deserializer), exercising the collection path per row.
            org.simdjson.ondemand.Deserializer<Object> rawElement = v -> v.toJsonString();
            org.simdjson.ondemand.Deserializer<List<Object>> rowDeserializer =
                    StdDeserializer.forList(rawElement);
            int lineCount = 0;
            for (OnDemandDocument doc : stream) {
                List<Object> row = doc.deserialize(rowDeserializer);
                assertTrue(row.size() >= 9, "row " + lineCount + " has " + row.size() + " columns");
                lineCount++;
            }
            assertTrue(lineCount > 100, "expected many NDJSON lines, saw " + lineCount);
        }
    }

    /** Deserialize NDJSON records that are JSON objects into a typed record. */
    @Test
    void streamOfObjectsIntoRecords() {
        String ndjson = "{\"name\":\"a\",\"n\":1}\n{\"name\":\"b\",\"n\":2}\n{\"name\":\"c\",\"n\":3}\n";
        record Row(String name, int n) {
        }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocumentStream stream = parser.iterateMany(ndjson.getBytes(java.nio.charset.StandardCharsets.UTF_8), 1 << 20, StreamFormat.NEWLINE_DELIMITED);
            int i = 0;
            for (OnDemandDocument doc : stream) {
                Row row = doc.deserialize(StdDeserializer.forClass(Row.class));
                assertEquals("abc".charAt(i), row.name().charAt(0));
                assertEquals(i + 1, row.n());
                i++;
            }
            assertEquals(3, i);
        }
    }
}