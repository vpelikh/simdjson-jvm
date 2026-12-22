# simdjson-jvm

A Java port of the [simdjson](https://github.com/simdjson/simdjson) C++ JSON parser.

The port follows the upstream simdjson design, mirroring the C++
implementation step by step. Work proceeds in small, focused increments.

## Usage

Requires JDK 25 (the project's toolchain). The Vector API (`jdk.incubator.vector`) is a hard
module dependency, so run with `--add-modules=jdk.incubator.vector` (the FFM padded buffers also
need `--enable-native-access=ALL-UNNAMED`). Every snippet below is exercised by
`org.simdjson.examples.ReadmeApiExamplesTest`.

### Which API should I use?

| You want to... | Use | Why |
|---|---|---|
| Read a few fields, once | **On-Demand** (`OnDemandParser`) | Lazy; only the bytes you touch are decoded, lowest allocation |
| Navigate freely / many passes | **DOM** (`DomParser`) | Fully materialized; random access and repeated traversal |
| Sweep a big DOM repeatedly without producing garbage | **DOM cursor** (`DomElement.cursor()`) | One mutable position stepped over tape slots instead of a view per node |
| Parse an NDJSON / JSON-seq stream | **Document stream** (`parseMany` / `iterateMany`) | Batched, bounded memory; one document at a time |
| Map JSON into records/POJOs | **Convert** (`JsonConverter`, or on-demand `deserialize`) | Reflection binding, no manual navigation |
| Typed read of one value at a path | **Compile-time JSON** (`CompileTimeJson`) | Reified generics (`List<Point>`) without a wrapper type |
| Build JSON | **Builder** (`JsonBuilder`) | Allocation-light string writer with escaping |
| Beautify JSON for humans | **Fractured JSON** (`FracturedJson`) | Fractured layout (tables, inline/expanded) |
| Strip whitespace / validate UTF-8 only | **Free functions** (`Simdjson.minify`, `validateUtf8`) | No parse at all |

Rule of thumb: **DOM** when you need the document as a tree; **On-Demand** when you consume it
once, top to bottom, or only need part of it; **Convert/CompileTimeJson** when the destination is
a typed Java object rather than raw JSON navigation.

### Free functions

**What.** `Simdjson.minify(buf, len, dst)` copies a document into `dst` with insignificant
whitespace removed; `Simdjson.validateUtf8(buf)` checks UTF-8 well-formedness. Neither builds a
parse tree.

**When to use.** Minify to shrink a document you will store or forward without re-parsing it; the
free-function minify is cheaper than parse-then-serialize. Validate when a document only needs a
correctness/encoding gate, not its contents.

**Notes.** `minify` does not validate JSON structure, only removes whitespace outside strings, so
it can be applied to slightly malformed input. `dst` must hold up to `len + SIMDJSON_PADDING`
bytes; the return value is the number of bytes written.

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

**What.** `PaddedInput`, `PaddedString`, and `PaddedMemoryMap` own a byte buffer with
`SIMDJSON_PADDING` trailing bytes; `PaddedStringView` is a borrowed, zero-copy slice of one.
The SIMD readers may over-read up to the padding, which is why the padding is required.

**When to use.** Use `PaddedString` for an in-memory `String`/`byte[]` you control, and
`PaddedMemoryMap` for large files (memory-mapped, no full copy). Prefer passing these over
`parse(byte[])`, which copies into the parser's own padded buffer on every call.

**Notes.** `PaddedInput.of(byte[])`/`PaddedInput.of(byte[], length)` wrap an existing array by
copying it into a padded buffer; `asView()` then borrows it. All are `AutoCloseable` and free
their memory on `close()`. A view must not outlive the buffer that owns it.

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

**What.** `DomParser.parse(...)` runs stage 1 + stage 2 and returns a `DomElement` tree backed
by the parser's tape. `DomElement`, `DomArray`, `DomObject` navigate it; `Document` is an
optional reusable buffer owner.

**When to use.** When you need random access, repeated traversal, or to hand a document around as
a tree. It is the most convenient API and the right default when parse cost is not the bottleneck.

**Notes.** A `DomParser` is reusable and its returned elements stay valid only until the next
`parse` on that parser (or `close()`). Reuse one parser across calls instead of allocating per
document. `parse(String)`/`parse(byte[])` copy into the parser buffer; `parse(PaddedInput)` uses
the provided padded buffer.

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

**Iterating.** `DomArray` iterates forward and, via `reversed()`/`reverseIterator()`,
allocation-free in reverse. `DomObject` iterates `KeyValuePair`s (unescaped key + value). The key is
decoded on demand: a walk that only reads values never pays for the member names, and
`keyLength()`/`keyEqualsBytes(utf8)` match a key straight off the tape without producing a `String`
(the counterpart of C++'s zero-copy `std::string_view` key).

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

**Stepping with a cursor.** `DomElement.cursor()` returns a `DomCursor`: one mutable position over
the same tape, moved with `firstChild()` / `nextSibling()` / `parent()` or flattened into
`nextInPreOrder()`, instead of the fresh wrapper object every `foreach` step hands back. Reading the
position uses `DomElement`'s typed accessors (`getString()`, `getInt64()`, `getDouble()`, …), and
`hasKey()` / `key()` reach the member name you are standing on. What you buy is that per-pass garbage
stops scaling with document size: a view walk produces hundreds of kilobytes of short-lived wrappers
per megabyte of input, a cursor sweep leaves a constant behind (its ancestor stack, reused across
`reset()`). What it costs depends on document shape, which is why both stay supported: measured on
nested input the pre-order sweep ran 2.6x faster than iterating views, was indistinguishable from it
on `twitter.json`, and was 19% *slower* on a wide flat array of numbers, where there was hardly a
wrapper to remove but the extra branch per element stayed. Error bars, method, and the reproduction
command are in [docs/perf/0011](docs/perf/0011-per-node-views-in-dom-traversal.md). Like every other
view here, a cursor is invalidated by the next parse on its parser.

```java
try (DomParser parser = new DomParser()) {
    DomCursor cursor = parser.parse(carsJson).cursor();

    double pressures = 0;                                  // preorder sweep: each leaf once
    do {
        if (cursor.type() == ElementType.DOUBLE) { pressures += cursor.getDouble(); }
    } while (cursor.nextInPreOrder());

    cursor.reset(parser.parse(tweetsJson));                // reuse the cursor's ancestor stack
    List<String> topFields = new ArrayList<>();
    for (boolean at = cursor.firstChild(); at; at = cursor.nextSibling()) {
        topFields.add(cursor.key());                       // tweetsJson is an object: keys exist
    }
}
```

**JSONPath.** `JsonPathQuery.query` evaluates a path and returns a `List<DomElement>`; `$[*]`
wildcards fan out. Use `isValid` to pre-check user-supplied paths.

```java
List<DomElement> makes = JsonPathQuery.query(root, "$[*].make");
boolean ok = JsonPathQuery.isValid("$.store.book[0].title");
```

**Reusing a `Document`.** `parseIntoDocument` reuses the same tape/string buffers across parses,
avoiding per-parse allocation when you parse repeatedly and discard the previous result.

```java
try (DomParser parser = new DomParser(); Document document = new Document()) {
    DomElement a = parser.parseIntoDocument(document, "[1,2,3]");
    DomElement b = parser.parseIntoDocument(document, "{\"x\":1}");  // reuses buffers
}
```

### Document stream (NDJSON / JSON sequences)

**What.** `DomParser.parseMany` and `OnDemandParser.iterateMany` return a stream that yields one
document at a time from a concatenated buffer (NDJSON, JSON lines, RFC 7464 sequences, comma
lists).

**When to use.** Log/telemetry ingestion and any file with many JSON values where loading the
whole thing as one document is wrong. It bounds memory to roughly one batch, not the whole input.

**Notes.** `StreamFormat` selects the framing and buys correctness/speed: `WHITESPACE_DELIMITED`
is the general default; `NEWLINE_DELIMITED` is faster because a document cannot contain a raw
line feed; `COMMA_DELIMITED_ARRAY` unwraps a single outer array; `JSON_SEQUENCE` handles RFC 7464
`RS`-delimited streams. Pick the narrowest format that matches your data.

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

### On-Demand API

**What.** `OnDemandParser.iterate(...)` returns a lazily-decoded document. Nothing is turned into
a tree; each accessor resumes the tape walk from where it is.

**When to use.** The best default for single-pass reads and large documents: fields you never
touch are never decoded, and there is no tree allocation. Ideal for extracting a handful of keys
out of a big payload.

**Notes.** On-demand is forward-only and consuming: reading a value advances the iterator, so an
object is read in field order. When you must look back at an already-passed field, save
`getCurrentPosition()` and `revertPosition(...)` instead of re-parsing. Prefer the narrow typed
getters (`getUint32`, `getInt64`, ...) over `getDouble` where the number type is known; the
`*InString` variants read numbers that are encoded as strings.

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

**Ordered-field recovery.** After `findField` consumes past a field, `revertPosition` rewinds to
a saved position without a full rescan, so a missed optional key stays cheap to recover.

**Field walking.** `KeySelector` + `forEach` visits only matched keys in a single pass and can
abort early by returning a non-`SUCCESS` `ErrorCode`; `OnDemandField.unescapedKey()` yields the key.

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

**Deserialization.** `OnDemandValue.deserialize(Deserializer<T>)` maps a value to a Java object.
Use the built-ins from `StdDeserializer` (scalars, `List`, `Map`, `Optional`) or
`StdDeserializer.forClass(Type)` for records/POJOs. Note the boxed-list form: use
`forList(forInteger())` for `List<Integer>`, and `forListOf(Type.class)` for `List<Record>`.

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

**Streaming.** `iterateMany` mirrors `parseMany` for the on-demand backend.

```java
try (OnDemandParser parser = new OnDemandParser()) {
    for (OnDemandDocument doc : parser.iterateMany(ndjson.getBytes(UTF_8))) {
        doc.atKey("a").getInt64();
    }
}
```

### Builder API

**What.** `JsonBuilder` writes JSON through begin/end object/array, field and value calls;
`JsonStringBuilder` is the underlying growing string buffer.

**When to use.** Generating JSON from scratch or assembling it incrementally, with correct string
escaping handled for you. Cheaper than building intermediate Java maps and serializing them.

**Notes.** Fields and values are appended in call order; nesting is explicit. String values are
escaped automatically; `addRawValue`/`addFieldRaw` splice pre-serialized JSON verbatim (the caller
owns its validity).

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

### Fractured JSON

**What.** A formatter that lays JSON out for humans by choosing per-container inline, compact
multiline, expanded, or column-aligned table layouts. `FracturedJson` formats a DOM node or a raw
JSON string; `FracturedJsonBuilder` is the streaming form.

**When to use.** Pretty-printing already-valid JSON for logs, dashboards, or config review, where
plain `prettify()` is too verbose (especially arrays of uniform objects). Not a general-purpose
serializer: it does not change data, only spacing.

**Notes.** `FracturedJsonOptions` tunes the behavior (max line length, inline complexity, number
alignment, padding). Defaults are sensible; reach for the options only when a specific layout is
required.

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

**What.** `JsonSerializer.toJson` maps Java objects to JSON; `JsonConverter` maps JSON to Java
objects (records, POJOs, collections, `Optional`, enums) either from a string, a `DomElement`, or
an `OnDemandDocument`.

**When to use.** When the destination is a typed Java object and you would otherwise hand-write
navigation and coercion. `JsonConverter.fromOnDemand` gives you the typed result with the
on-demand low allocation.

**Notes.** Binding is by name; use `@JsonName` when the JSON key differs from the member name
(there is no implicit snake_case mapping), `@JsonAlias` for alternates, `@JsonIgnore` to skip,
`@JsonDefaultValue` for missing values. Generic targets need a `TypeReference`.
`OnDemandSerialization` re-emits an on-demand node without going through the DOM.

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

Other binding annotations: `@JsonInclude`, `@JsonNaming` (+ `CaseStyle`), `@JsonFlatten`,
`@JsonTransparent`, `@JsonDenyUnknownFields`.

### Compile-time JSON (reified typed access)

**What.** `CompileTimeJson` parses or extracts a typed value using a `Class` or a reified
`TypeReference`, and adds path/pointer accessors that return the target type directly. It is the
Java analogue of the C++ compile-time JSON accessors, implemented with reflection.

**When to use.** When you want a typed value at a known path, including generic targets like
`List<Point>`, without declaring a wrapper record or navigating by hand. `reader(...)` gives a
reusable, pre-compiled accessor for a hot path.

**Notes.** `parse` types a whole literal; `extract` reads a JSONPath out of an on-demand value and
deserializes it; `extractPointer` uses a JSON pointer. Because on-demand is consuming, extract on a
fresh `iterate` per read unless you rewind.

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

**What.** Parse and access failures surface as `SimdjsonError` (a `RuntimeException`) carrying an
`ErrorCode`. Some container operations instead return an `ErrorCode` for callers that avoid
exceptions.

**When to use.** Catch `SimdjsonError` around `parse`/`iterate`, or check the returned `ErrorCode`
from `forEach` when you want error propagation without exceptions.

**Notes.** `ErrorCode.isError()`/`isFatal()` classify the code; `errorMessage()` is human-readable.
Distinguish "no such field" (`NO_SUCH_FIELD`) from a type mismatch (`INCORRECT_TYPE`) when
validating input.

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

## Build & publish

`./gradlew build` compiles and tests everything on JDK 25; `./gradlew jmh`
(`-Pjmh.include='Jackson'` runs the third-party throughput comparison against Jackson,
see [`src/jmh/BENCHMARKS.md`](src/jmh/BENCHMARKS.md)), `./gradlew jazzerFuzz`, ... cover the
benchmarking extras (see the workflow docs in `.github/`). Measured performance findings —
including the optimisations that did **not** pay — live in
[`docs/perf/`](docs/perf/README.md).

The library is published to Maven Central as `io.github.vpelikh:simdjson-jvm` by
[`.github/workflows/publish.yml`](.github/workflows/publish.yml):

* **Snapshots** — every push to `main` publishes the `-SNAPSHOT` version from
  [`gradle.properties`](gradle.properties) to the Central snapshot repository. Consume them with:

  ```kotlin
  repositories { maven("https://central.sonatype.com/repository/maven-snapshots/") }
  dependencies { implementation("io.github.vpelikh:simdjson-jvm:0.1.1-SNAPSHOT") }
  ```

* **Releases** — run the *Publish* workflow manually ("Run workflow"):
  * leave **version** empty to auto-increment (patch bump of the newest `v*` tag; the very first
    release strips `-SNAPSHOT` from `gradle.properties`);
  * or type an exact version (`1.2.0`, or e.g. `1.0.0-rc1` for pre-releases).

  A release uploads signed sources/javadoc jars through the Central Publisher API, waits until
  Maven Central reports the deployment **PUBLISHED**, tags the commit as `v<version>`, and bumps
  `gradle.properties` to the next patch `-SNAPSHOT` (commit marked `[skip ci]`). If Central
  validation rejects the bundle, the job fails before anything is tagged.

Setup requirements (one-time, repo **Settings → Secrets and variables → Actions**):

| Secret | Purpose |
| --- | --- |
| `CENTRAL_USERNAME` / `CENTRAL_PASSWORD` | user token from <https://central.sonatype.com/profile> (namespace `io.github.vpelikh` must be registered) |
| `SIGNING_KEY` | ASCII-armored OpenPGP private key (`gpg --armor --export-secret-keys <KEYID>`) |
| `SIGNING_KEY_PASSWORD` | passphrase of that key |

Local dry run (no credentials needed for the snapshot path):
`./gradlew publishAllPublicationsToMavenCentralRepository -Pversion=0.0.0-test-SNAPSHOT`
