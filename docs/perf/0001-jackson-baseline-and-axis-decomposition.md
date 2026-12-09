# 0001. Split third-party comparisons into pipeline and traversal axes

- Status: methodology (in force for every perf finding below)
- Area: benchmarking / third-party comparison
- Commits: `8d74bcd` (add Jackson 3 suites), `b638240` (decompose the asymmetry)
- Provenance: recorded from the commit bodies; the suites ship in `src/jmh`

## Problem with the first comparison

`JacksonParseBenchmark` compared simdjson-jvm against Jackson by parsing a document and counting its
scalar values through each library's idiomatic read API. That conflated two different costs:

- simdjson-jvm materialises DOM element wrappers **lazily**, so navigation charges representation
  cost per element visited;
- Jackson builds its whole `JsonNode` graph **eagerly** inside `readTree`, paying the same
  representation cost inside the parse phase.

A single headline ratio therefore mixed "who parses faster" with "who represents cheaper", in
opposite directions for the two libraries.

## Resolution

Add `JacksonMaterializeBenchmark`: both arms turn bytes into their canonical model
(`DomParser` tape build vs `ObjectMapper.readTree`) and consume only O(1) root metadata, so nothing
is traversed. That measures the parse pipeline alone. `JacksonParseBenchmark` is labelled honestly
as "parse + typed traversal through each library's idiomatic read API".

Two caveats pinned in the sources:

- Arms are cross-validated before timing — the materialize suite on identical root arity, the parse
  suite against the simdjson DOM scalar count (`diff_results` culture). A fast-but-wrong arm aborts
  the run instead of winning.
- `jackson_stream` counts tokens without touching payloads (Jackson decodes strings and numbers
  lazily). It is a structural-scan upper bound, not an equal-work decode; never quote it as "Jackson
  parses this much faster".

## How to reproduce

```bash
./gradlew jmhJar
java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -DSIMDJSON_BENCHMARK_DATA_DIR=$PWD/build/benchmark-data \
     -jar build/libs/simdjson-jvm-*-*-jmh.jar 'Jackson(Materialize|Parse)Benchmark' -f 1
```

`./gradlew benchTest` pins cross-library agreement outside JMH.

Jackson 3 (`tools.jackson.core:jackson-databind`, version pinned in `build.gradle.kts`) sits on the
jmh/benchTest classpaths only; the published library stays dependency-free.

Every finding below was measured through these two suites, so compare an arm only against the same
arm in another finding — and expect absolute ops/s to move between hosts.
