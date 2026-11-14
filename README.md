# simdjson-java

A Java port of the [simdjson](https://github.com/simdjson/simdjson) C++ JSON parser.

# Usage

Requires JDK 25 (the project's toolchain). The Vector API (`jdk.incubator.vector`) is a hard
module dependency, so run with `--add-modules=jdk.incubator.vector` (the FFM padded buffers also
need `--enable-native-access=ALL-UNNAMED`). Every snippet below is exercised by
`org.simdjson.examples.ReadmeApiExamplesTest`.

### Free functions

```java
import org.simdjson.Simdjson;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

try (Arena arena = Arena.ofConfined()) {
    MemorySegment buf = arena.allocateFrom("  { \"a\" : 1 }  ");
    MemorySegment dst = arena.allocate(buf.byteSize());
    long n = Simdjson.minify(buf, buf.byteSize(), dst);   // -> {"a":1}

    boolean valid = Simdjson.validateUtf8(buf);            // UTF-8 validation, no parsing
}
```

### Padded inputs

`PaddedInput` / `PaddedString` / `PaddedMemoryMap` own a buffer with `SIMDJSON_PADDING` trailing
bytes so the SIMD readers can over-read. Use `PaddedString` for Strings, `PaddedMemoryMap` for
large files, and `PaddedInput.of(byte[])` to wrap an array.

```java
import org.simdjson.PaddedInput;
import org.simdjson.PaddedString;
import org.simdjson.dom.DomParser;

try (PaddedInput input = PaddedInput.of("[1,2,3]".getBytes(UTF_8));
     DomParser parser = new DomParser()) {
    parser.parse(input);                       // byte[] wrapper
}

try (PaddedString json = PaddedString.load("twitter.json")) {
    json.view();                               // zero-copy PaddedStringView
}
```

### DOM API

```java
import org.simdjson.dom.*;

try (DomParser parser = new DomParser()) {
    DomElement root = parser.parse(json);                 // also: parse(byte[]), parse(String)
    long count = root.atKey("search_metadata").atKey("count").getInt64();

    // typed access and type predicates
    DomElement status = root.atKey("statuses").at(0);
    ElementType type = status.atKey("text").type();       // STRING, INT64, DOUBLE, ...
    long id = status.atKey("id").getInt64();
    boolean number = status.atKey("retweet_count").isNumber();

    // navigation: key, index, JSON pointer, JSONPath
    root.atPointer("/search_metadata/count");
    root.atPath("$.statuses[1].retweet_count");

    // re-serialization
    String min = root.minify();                           // compact
    String pretty = root.prettify();                      // indented
}
```

Iterate arrays (forward and, allocation-free, in reverse) and objects:

```java
try (DomParser parser = new DomParser()) {
    DomArray cars = parser.parse(carsJson).getArray();
    for (DomElement car : cars) { car.atKey("make").getString(); }
    for (DomElement car : cars.reversed()) { /* reverse, no index math */ }

    DomObject meta = parser.parse(json).atKey("search_metadata").getObject();
    for (KeyValuePair field : meta) {
        String key = field.key();
        DomElement value = field.value();
    }
}
```

JSONPath queries with `$[*]` wildcards return a list:

```java
List<DomElement> makes = JsonPathQuery.query(root, "$[*].make");
boolean ok = JsonPathQuery.isValid("$.store.book[0].title");
```

`Document` is a reusable tape/string buffer when you want to avoid re-allocating per parse:

```java
try (DomParser parser = new DomParser(); Document document = new Document()) {
    DomElement a = parser.parseIntoDocument(document, "[1,2,3]");
    DomElement b = parser.parseIntoDocument(document, "{\"x\":1}");  // reuses buffers
}
```

### Document stream (NDJSON / JSON sequences)

```java
import org.simdjson.StreamFormat;

String ndjson = "{\"foo\":1}\n{\"foo\":2}\n{\"foo\":3}";
try (DomParser parser = new DomParser();
     DomDocumentStream stream = parser.parseMany(ndjson.getBytes(UTF_8),
             /* batchSize */ 1_000_000, StreamFormat.NEWLINE_DELIMITED)) {
    for (DomElement doc : stream) {
        doc.atKey("foo").getInt64();
    }
}
```

`StreamFormat` selects the framing: `WHITESPACE_DELIMITED` (default, NDJSON/JSONL),
`NEWLINE_DELIMITED`, `COMMA_DELIMITED`, `COMMA_DELIMITED_ARRAY` (a single outer array), and
`JSON_SEQUENCE` (RFC 7464, `RS`-delimited).

### On-Demand API

Lazy, incremental access. `iterate` returns a document you navigate without materializing a DOM.

```java
import org.simdjson.ondemand.*;

try (OnDemandParser parser = new OnDemandParser()) {
    OnDemandDocument tweets = parser.iterate(json);       // also iterate(byte[]), iterate(PaddedStringView)
    long count = tweets.atKey("search_metadata").atKey("count").getInt64();

    // typed getters: getUint64/getInt64/getUint32/getInt32/getUint16/getInt16/getUint8/getInt8,
    // getFloat/getDouble, getString, getBool, isNull, and *InString variants for quoted numbers
    OnDemandArray statuses = tweets.atKey("statuses").getArray();
    long n = statuses.countElements();
    String text = statuses.at(1).atKey("text").getString();

    // JSON pointer / JSONPath
    tweets.atPointer("/search_metadata/count");
    tweets.atPath("$.statuses[0].id");
}
```

Explicit container views, ordered-field recovery, and field iteration:

```java
OnDemandObject obj = parser.iterate("{\"a\":1,\"b\":2,\"c\":3}").getObject();

// Rewind to a saved position instead of rescanning after a missed optional field.
OnDemandObject.ObjectPosition pos = obj.getCurrentPosition();
obj.findField("a").getInt64();
obj.revertPosition(pos);
obj.findField("b").getInt64();

// Single-pass field walk with a match set.
KeySelector selector = KeySelector.of("a", "b");
ErrorCode e = obj.forEach(selector, (index, value) -> {
    long v = value.getInt64();
    return ErrorCode.SUCCESS;                 // return an error code to abort early
});

// Field keys (unescaped).
OnDemandField field = obj.iterator().next();
String key = field.unescapedKey();
```

Generic deserialization to Java objects (scalars, collections, records/POJOs):

```java
import org.simdjson.ondemand.StdDeserializer;

record Point(int x, int y) { }

// built-ins
int i = parser.iterate("42").deserialize(StdDeserializer.forInteger());
List<Integer> xs = parser.iterate("[1,2,3]")
        .deserialize(StdDeserializer.forList(StdDeserializer.forInteger()));

// records/POJOs by reflection (also: forListOf, forMap, forOptional)
Point p = parser.iterate("{\"x\":1,\"y\":2}")
        .deserialize(StdDeserializer.forClass(Point.class));
```

On-demand document stream (`iterateMany`) mirrors `parseMany`:

```java
try (OnDemandParser parser = new OnDemandParser()) {
    for (OnDemandDocument doc : parser.iterateMany(ndjson.getBytes(UTF_8))) {
        doc.atKey("a").getInt64();
    }
}
```

### Builder API

```java
import org.simdjson.builder.JsonBuilder;

String json = new JsonBuilder()
        .beginObject()
        .addField("name", "Alice")
        .addField("age", 30L)
        .addFieldArray("scores").addValue(1L).addValue(2L).endArray()
        .endObject()
        .toString();                 // {"name":"Alice","age":30,"scores":[1,2]}
```

Also: `addFieldNull`, `addField(double/boolean)`, `addFieldRaw`, `addFieldObject`/`addFieldArray`,
and the array-side `addValue*` / `addStringValue` / `addRawValue` / `addValueNull`.
`JsonStringBuilder` is the lower-level string sink.

### Fractured JSON

```java
import org.simdjson.dom.FracturedJson;
import org.simdjson.dom.FracturedJsonOptions;
import org.simdjson.builder.FracturedJsonBuilder;

String pretty = FracturedJson.fracturedJson(domElement);          // DOM -> fractured layout
String fromStr = FracturedJson.fracturedJsonString(carsJson);     // JSON string -> fractured layout

FracturedJsonOptions opts = new FracturedJsonOptions();
opts.setMaxTotalLineLength(50);                                  // tuning knobs
opts.setNumberAlignment(NumberListAlignment.RIGHT);

FracturedJsonBuilder builder = new FracturedJsonBuilder(opts);   // streaming form
builder.append(domElement);
String out = builder.str();
```

### Serialization and JSON ⇄ POJO

```java
import org.simdjson.builder.JsonSerializer;
import org.simdjson.convert.JsonConverter;
import org.simdjson.convert.TypeReference;
import org.simdjson.annotation.*;

// Object -> JSON (reflection-based, records and POJOs)
String s = JsonSerializer.toJson(Map.of("a", "x"));

// JSON -> POJO
record Car(String make, String model, int year,
           @JsonName("tire_pressure") List<Double> tirePressure) { }

Car car = JsonConverter.fromJson(
        "{\"make\":\"Toyota\",\"model\":\"Camry\",\"year\":2018,\"tire_pressure\":[40.1,39.9]}",
        Car.class);

// Generic targets
List<Car> cars = JsonConverter.fromJson(carsJson, new TypeReference<List<Car>>() { });

// From an already-parsed document
JsonConverter.fromDom(domElement, Car.class);
JsonConverter.fromOnDemand(onDemandDoc, Car.class);

// On-demand raw re-serialization
String raw = org.simdjson.ondemand.OnDemandSerialization.toJsonString(onDemandDoc);
```

Binding annotations: `@JsonName`, `@JsonAlias`, `@JsonIgnore`, `@JsonDefaultValue`,
`@JsonInclude`, `@JsonNaming` (+ `CaseStyle`), `@JsonFlatten`, `@JsonTransparent`,
`@JsonDenyUnknownFields`. Note: `@JsonName` is required when the JSON key differs from the
component/field name (e.g. `tire_pressure` vs `tirePressure`).

### Compile-time JSON (reified typed access)

```java
import org.simdjson.convert.CompileTimeJson;
import org.simdjson.convert.TypeReference;

record Config(int port, String host) { }
record Point(int x, int y) { }

Config c = CompileTimeJson.parse("{\"port\":8080,\"host\":\"localhost\"}", Config.class);
List<Point> pts = CompileTimeJson.parse("[{\"x\":1,\"y\":2}]", new TypeReference<List<Point>>() { });

// Typed path access over an on-demand value
OnDemandValue doc = parser.iterate(DOC).getValue();
Point first = CompileTimeJson.extract(doc, "$.points[0]", Point.class);
Point p = CompileTimeJson.extractFrom(DOC, "$.person", Person.class);   // straight from a literal
Point viaPointer = CompileTimeJson.extractPointer(doc, "/person", Point.class);

// Reusable typed reader
CompileTimeJson.TypedReader<Point> reader = CompileTimeJson.reader("$.points[0]", Point.class);
Point fromReader = reader.read(parser.iterate(DOC).getValue());
```

### Error handling

The DOM/on-demand APIs throw `SimdjsonError`, carrying an `ErrorCode`. In the no-exceptions style,
containers also return `ErrorCode` values (e.g. `forEach`).

```java
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

try {
    root.atKey("missing").getInt64();
} catch (SimdjsonError e) {
    ErrorCode code = e.error();      // e.g. ErrorCode.NO_SUCH_FIELD
    boolean fatal = code.isFatal();
    String msg = code.errorMessage();
}
```
