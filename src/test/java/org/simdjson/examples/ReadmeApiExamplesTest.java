package org.simdjson.examples;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.PaddedInput;
import org.simdjson.PaddedString;
import org.simdjson.Simdjson;
import org.simdjson.SimdjsonError;
import org.simdjson.StreamFormat;
import org.simdjson.annotation.JsonIgnore;
import org.simdjson.annotation.JsonName;
import org.simdjson.builder.FracturedJsonBuilder;
import org.simdjson.builder.JsonBuilder;
import org.simdjson.builder.JsonSerializer;
import org.simdjson.convert.CompileTimeJson;
import org.simdjson.convert.JsonConverter;
import org.simdjson.convert.TypeReference;
import org.simdjson.dom.Document;
import org.simdjson.dom.DomArray;
import org.simdjson.dom.DomCursor;
import org.simdjson.dom.DomDocumentStream;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.ElementType;
import org.simdjson.dom.FracturedJson;
import org.simdjson.dom.JsonPathQuery;
import org.simdjson.dom.KeyValuePair;
import org.simdjson.ondemand.KeySelector;
import org.simdjson.ondemand.OnDemandArray;
import org.simdjson.ondemand.OnDemandDocument;
import org.simdjson.ondemand.OnDemandField;
import org.simdjson.ondemand.OnDemandObject;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;
import org.simdjson.ondemand.StdDeserializer;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every example that appears in {@code README.md}, as runnable assertions. Keeps the
 * documented public API honest: if a snippet in the README stops compiling or changes
 * behavior, this test fails. Mirrors the style of {@code ReadmeExamplesTest} and
 * {@code QuickstartExamplesTest}, but covers the full public surface (DOM, on-demand,
 * builder, serialization, conversion, compile-time JSON, error model).
 */
class ReadmeApiExamplesTest {

    private static final String TWITTER_LIKE = """
            {
              "search_metadata": { "count": 100, "max_id": 505874924095815700 },
              "statuses": [
                { "id": 1, "text": "hello", "retweet_count": 5,  "user": { "screen_name": "a" } },
                { "id": 2, "text": "world", "retweet_count": 12, "user": { "screen_name": "b" } }
              ]
            }
            """;

    private static final String CARS = """
            [ { "make": "Toyota", "model": "Camry",  "year": 2018, "tire_pressure": [ 40.1, 39.9, 37.7, 40.4 ] },
              { "make": "Kia",    "model": "Soul",   "year": 2012, "tire_pressure": [ 30.1, 31.0, 28.6, 28.7 ] },
              { "make": "Toyota", "model": "Tercel", "year": 1999, "tire_pressure": [ 29.8, 30.0, 30.2, 30.5 ] } ]
            """;

    // ------------------------------------------------------------------ DOM

    @Test
    void domQuickstart() {
        try (DomParser parser = new DomParser()) {
            DomElement tweets = parser.parse(TWITTER_LIKE);
            long count = tweets.atKey("search_metadata").atKey("count").getInt64();
            assertEquals(100L, count);
        }
    }

    @Test
    void domTypedAccessAndTypes() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(TWITTER_LIKE);
            DomElement first = root.atKey("statuses").at(0);
            assertEquals(ElementType.STRING, first.atKey("text").type());
            assertTrue(first.atKey("retweet_count").isNumber());
            assertEquals(5L, first.atKey("retweet_count").getInt64());
            assertEquals("hello", first.atKey("text").getString());
        }
    }

    @Test
    void domKeyedAndIndexedNavigation() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(TWITTER_LIKE);
            assertEquals(2, root.atKey("statuses").getArray().size());
            assertEquals(1L, root.atKey("statuses").at(0).atKey("id").getInt64());
            // JSON pointer and JSONPath.
            assertEquals(100L, root.atPointer("/search_metadata/count").getInt64());
            assertEquals(12L, root.atPath("$.statuses[1].retweet_count").getInt64());
        }
    }

    @Test
    void domIterationIncludingReverse() {
        try (DomParser parser = new DomParser()) {
            DomArray cars = parser.parse(CARS).getArray();
            List<String> makes = new ArrayList<>();
            for (DomElement car : cars) {
                makes.add(car.atKey("make").getString());
            }
            assertEquals(List.of("Toyota", "Kia", "Toyota"), makes);
            List<DomElement> reversed = new ArrayList<>();
            for (DomElement car : cars.reversed()) {   // allocation-free reverse iteration
                reversed.add(car);
            }
            assertEquals("Tercel", reversed.get(0).atKey("model").getString());
        }
    }

    @Test
    void domObjectIteration() {
        try (DomParser parser = new DomParser()) {
            DomObject meta = parser.parse(TWITTER_LIKE).atKey("search_metadata").getObject();
            assertEquals(2, meta.size());
            List<String> keys = new ArrayList<>();
            for (KeyValuePair field : meta) {
                keys.add(field.key());
            }
            assertEquals(List.of("count", "max_id"), keys);
        }
    }

    @Test
    void domCursorSweepAndReuse() {
        try (DomParser parser = new DomParser()) {
            DomCursor cursor = parser.parse(CARS).cursor();

            double pressures = 0;
            int doubles = 0;
            do {
                if (cursor.type() == ElementType.DOUBLE) {
                    pressures += cursor.getDouble();
                    doubles++;
                }
            } while (cursor.nextInPreOrder());
            assertEquals(12, doubles);                       // four tire pressures per car, each once
            assertEquals(397.0, pressures, 1e-6);
            assertTrue(cursor.isExhausted());                // a finished walk stays finished

            cursor.reset(parser.parse(TWITTER_LIKE));        // same cursor, next document
            List<String> topFields = new ArrayList<>();
            for (boolean at = cursor.firstChild(); at; at = cursor.nextSibling()) {
                assertTrue(cursor.hasKey());                 // member of an object
                topFields.add(cursor.key());
            }
            assertEquals(List.of("search_metadata", "statuses"), topFields);
        }
    }

    @Test
    void domSerializationMinifyAndPrettify() {
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse("[1, 2, 3]");
            assertEquals("[1,2,3]", doc.minify());
            assertTrue(doc.prettify().contains("\n"));
            assertEquals("[1,2,3]", doc.toJsonString());
        }
    }

    @Test
    void domJsonPathWildcard() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse(CARS);
            List<DomElement> allMakes = JsonPathQuery.query(root, "$[*].make");
            assertEquals(3, allMakes.size());
            assertTrue(JsonPathQuery.isValid("$.store.book[0].title"));
        }
    }

    @Test
    void domDocumentStream() {
        String ndjson = "{\"foo\":1}\n{\"foo\":2}\n{\"foo\":3}";
        List<Long> seen = new ArrayList<>();
        try (DomParser parser = new DomParser();
             DomDocumentStream stream = parser.parseMany(ndjson.getBytes(StandardCharsets.UTF_8),
                     /* batchSize */ 1_000_000, StreamFormat.NEWLINE_DELIMITED)) {
            for (DomElement doc : stream) {
                seen.add(doc.atKey("foo").getInt64());
            }
        }
        assertEquals(List.of(1L, 2L, 3L), seen);
    }

    @Test
    void parseIntoReusedDocument() {
        try (DomParser parser = new DomParser();
             Document document = new Document()) {
            DomElement a = parser.parseIntoDocument(document, "[1,2,3]");
            assertEquals(3, a.getArray().size());
            DomElement b = parser.parseIntoDocument(document, "{\"x\":1}");
            assertEquals(1L, b.atKey("x").getInt64());
        }
    }

    // ------------------------------------------------------------------ padded inputs

    @Test
    void paddedInputsAndFiles() throws Exception {
        // From a byte[] (copies into a padded buffer).
        try (PaddedInput input = PaddedInput.of("[1,2,3]".getBytes(StandardCharsets.UTF_8));
             DomParser parser = new DomParser()) {
            assertEquals(3, parser.parse(input).getArray().size());
        }
        // From a String, exposing a zero-copy view.
        try (PaddedString json = PaddedString.of("{\"a\":1}");
             OnDemandParser parser = new OnDemandParser()) {
            assertEquals(1L, parser.iterate(json.view()).atKey("a").getInt64());
        }
    }

    // ------------------------------------------------------------------ on-demand

    @Test
    void onDemandQuickstart() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument tweets = parser.iterate(TWITTER_LIKE);
            long count = tweets.atKey("search_metadata").atKey("count").getInt64();
            assertEquals(100L, count);
        }
    }

    @Test
    void onDemandTypedGetters() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandDocument doc = parser.iterate(TWITTER_LIKE);
            assertEquals(100L, doc.atKey("search_metadata").atKey("count").getUint64());
            assertTrue(doc.atKey("search_metadata").type().name().length() > 0);
            OnDemandArray statuses = doc.atKey("statuses").getArray();
            assertEquals(2, statuses.countElements());
            assertEquals("world", statuses.at(1).atKey("text").getString());
        }
    }

    @Test
    void onDemandDeserializeBuiltIns() {
        try (OnDemandParser parser = new OnDemandParser()) {
            assertEquals(42, parser.iterate("42").deserialize(StdDeserializer.forInteger()));
            assertEquals(List.of(1, 2, 3),
                    parser.iterate("[1,2,3]").deserialize(StdDeserializer.forList(StdDeserializer.forInteger())));
        }
    }

    @Test
    void onDemandDeserializeRecords() {
        record Point(int x, int y) { }
        try (OnDemandParser parser = new OnDemandParser()) {
            Point p = parser.iterate("{\"x\":1,\"y\":2}")
                    .deserialize(StdDeserializer.forClass(Point.class));
            assertEquals(new Point(1, 2), p);
        }
    }

    @Test
    void onDemandOrderedFieldRecovery() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandObject obj = parser.iterate("{\"a\":1,\"b\":2,\"c\":3}").getObject();
            OnDemandObject.ObjectPosition pos = obj.getCurrentPosition();
            obj.findField("a").getInt64();      // consume "a"
            obj.revertPosition(pos);            // rewind; no full rescan
            assertEquals(2L, obj.findField("b").getInt64());
        }
    }

    @Test
    void onDemandKeySelectorForEach() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandObject obj = parser.iterate("{\"a\":1,\"zzz\":9,\"b\":2}").getObject();
            KeySelector selector = KeySelector.of("a", "b");
            List<Long> matched = new ArrayList<>();
            ErrorCode e = obj.forEach(selector, (index, value) -> {
                matched.add(value.getInt64());
                return ErrorCode.SUCCESS;
            });
            assertEquals(ErrorCode.SUCCESS, e);
            assertEquals(List.of(1L, 2L), matched);
        }
    }

    @Test
    void onDemandKeyFields() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandObject obj = parser.iterate("{\"firstName\":1}").getObject();
            OnDemandField field = obj.iterator().next();
            assertEquals("firstName", field.unescapedKey());
        }
    }

    @Test
    void onDemandStream() {
        try (OnDemandParser parser = new OnDemandParser()) {
            String ndjson = "{\"a\":1}\n{\"a\":2}\n{\"a\":3}";
            List<Long> got = new ArrayList<>();
            for (OnDemandDocument doc : parser.iterateMany(ndjson.getBytes(StandardCharsets.UTF_8))) {
                got.add(doc.atKey("a").getInt64());
            }
            assertEquals(List.of(1L, 2L, 3L), got);
        }
    }

    // ------------------------------------------------------------------ builder

    @Test
    void jsonBuilder() {
        String json = new JsonBuilder()
                .beginObject()
                .addField("name", "Alice")
                .addField("age", 30L)
                .addFieldArray("scores").addValue(1L).addValue(2L).endArray()
                .endObject()
                .toString();
        assertEquals("{\"name\":\"Alice\",\"age\":30,\"scores\":[1,2]}", json);
    }

    @Test
    void fracturedJson() {
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse(CARS);
            String pretty = FracturedJson.fracturedJson(doc);
            assertTrue(pretty.contains("Toyota"));
        }
    }

    @Test
    void fracturedJsonBuilder() {
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse("{\"a\":1,\"b\":[1,2,3]}");
            FracturedJsonBuilder builder = new FracturedJsonBuilder();
            builder.append(doc);
            assertTrue(builder.str().contains("\"a\""));
        }
    }

    // ------------------------------------------------------------------ JSON <-> POJO

    record Car(String make, String model, int year,
               @JsonName("tire_pressure") List<Double> tirePressure) { }

    record Person(@JsonName("full_name") String name, int age, @JsonIgnore String secret) { }

    @Test
    void objectToJson() {
        assertEquals("{\"a\":\"x\"}", JsonSerializer.toJson(Map.of("a", "x")).replace("\n", ""));
    }

    @Test
    void jsonToPojo() {
        Car car = JsonConverter.fromJson(
                "{\"make\":\"Toyota\",\"model\":\"Camry\",\"year\":2018,\"tire_pressure\":[40.1,39.9]}",
                Car.class);
        assertEquals("Toyota", car.make());
        assertEquals(2, car.tirePressure().size());
    }

    @Test
    void jsonToGenericPojo() {
        List<Car> cars = JsonConverter.fromJson(CARS, new TypeReference<List<Car>>() { });
        assertEquals(3, cars.size());
        assertEquals("Kia", cars.get(1).make());
    }

    @Test
    void annotationsHonored() {
        Person p = JsonConverter.fromJson("{\"full_name\":\"Alice\",\"age\":30,\"secret\":\"x\"}", Person.class);
        assertEquals("Alice", p.name());
        assertEquals(30, p.age());
    }

    // ------------------------------------------------------------------ compile-time JSON

    @Test
    void compileTimeJson() {
        record Config(int port, String host) { }
        Config c = CompileTimeJson.parse("{\"port\":8080,\"host\":\"localhost\"}", Config.class);
        assertEquals(new Config(8080, "localhost"), c);

        record Point(int x, int y) { }
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandValue doc = parser.iterate("{\"points\":[{\"x\":1,\"y\":2}]}").getValue();
            Point p = CompileTimeJson.extract(doc, "$.points[0]", Point.class);
            assertEquals(new Point(1, 2), p);
        }
    }

    @Test
    void compileTimeJsonReader() {
        record Point(int x, int y) { }
        CompileTimeJson.TypedReader<Point> reader = CompileTimeJson.reader("$.p", Point.class);
        try (OnDemandParser parser = new OnDemandParser()) {
            Point p = reader.read(parser.iterate("{\"p\":{\"x\":3,\"y\":4}}").getValue());
            assertEquals(new Point(3, 4), p);
        }
    }

    // ------------------------------------------------------------------ free functions

    @Test
    void minifyAndValidateUtf8() {
        byte[] json = " { \"a\" : 1 } ".getBytes(StandardCharsets.UTF_8);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate(json.length + 64);
            MemorySegment.copy(json, 0, buf, ValueLayout.JAVA_BYTE, 0, json.length);
            MemorySegment dst = arena.allocate(json.length + 64);
            long n = Simdjson.minify(buf, json.length, dst);
            String minified = new String(dst.asSlice(0, n).toArray(ValueLayout.JAVA_BYTE), StandardCharsets.UTF_8);
            assertEquals("{\"a\":1}", minified);

            MemorySegment valid = arena.allocateFrom("héllo");
            assertTrue(Simdjson.validateUtf8(valid, valid.byteSize()));
        }
    }

    // ------------------------------------------------------------------ error model

    @Test
    void errorModel() {
        try (DomParser parser = new DomParser()) {
            DomElement root = parser.parse("{\"a\":1}");
            SimdjsonError error = org.junit.jupiter.api.Assertions.assertThrows(
                    SimdjsonError.class, () -> root.atKey("missing").getInt64());
            assertEquals(ErrorCode.NO_SUCH_FIELD, error.error());
            assertTrue(error.error().isError());
            assertFalse(error.error().isFatal());
        }
    }
}