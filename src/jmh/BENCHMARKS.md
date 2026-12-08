# simdjson-jvm benchmarks

JMH benchmark suite for `simdjson-jvm`, ported from the C++ `c++/benchmark/` layout.

## Layout

```
src/benchSupport/java/org/simdjson/benchmark/
  harness/        corpus loading, result diffing, generators  (port of json_benchmark/*.h)
                  JsonStats = per-block structural stats       (port of benchmarker.h)
  perfdiff/       regression detector                         (port of dom/perfdiff.cpp)
  baseline/       C++ same-hardware comparison
  vector/         Vector API lane-width detection             (tuning support)
  benchfeatures/  feature-file generator + cost report        (genfeaturejson.rb + benchfeatures.cpp)
src/jmh/java/org/simdjson/benchmark/
  dom/        ParseBenchmark            c++/benchmark/dom/parse.cpp
              ParseStreamBenchmark      c++/benchmark/dom/parse_stream.cpp
              Stage1Benchmark           c++/benchmark/dom/parse.cpp -s stage1
              StreamFormatsBenchmark    c++/benchmark/bench_stream_formats.cpp
  domapi/     DomApiBenchmark           c++/benchmark/bench_dom_api.cpp (serialize/minify/prettify,
                                        numbers scan variants, twitter derivations, surrogate pairs)
              ParseCallBenchmark        c++/benchmark/bench_parse_call.cpp
              CorpusBenchmark           c++/benchmark/get_corpus_benchmark.cpp
              (benchmarker.h json_stats is JsonStats + FeatureReport)
  workload/   TopTweetBenchmark         c++/benchmark/top_tweet/
              KostyaBenchmark           c++/benchmark/kostya/
              DistinctUserIdBenchmark   c++/benchmark/distinct_user_id/
              FindTweetBenchmark        c++/benchmark/find_tweet/
              LargeRandomBenchmark      c++/benchmark/large_random/ + largerandom/
              AmazonCellphonesBenchmark c++/benchmark/{large_,}amazon_cellphones/
              PartialTweetsBenchmark    c++/benchmark/partial_tweets/
              JsonToMsgpackBenchmark    c++/benchmark/json2msgpack/
              AccessorPerformanceBenchmark c++/benchmark/accessor_performance/
              FromBenchmark             c++/benchmark/from/
              CarBuilderBenchmark       c++/benchmark/car_builder/
  benchfeatures/
              BenchFeaturesBenchmark    c++/benchmark/benchfeatures.cpp
  staticreflect/
              TwitterStaticReflectBenchmark  c++/benchmark/static_reflect/twitter_benchmark/
              CitmStaticReflectBenchmark     c++/benchmark/static_reflect/citm_catalog_benchmark/
  thirdparty/ JacksonParseBenchmark      full-doc parse vs Jackson (tree + streaming arms)
              JacksonTopTweetBenchmark   top_tweet workload vs Jackson (tree + databind POJO arms)
```

Reference-only C++ files (the third-party comparison harnesses: `nlohmann_json`, `rapidjson`,
`yyjson`, `sajson`, `boostjson` and their msgpack/SAX variants, plus the Rust `serde` FFI) are
**not** ported, per the issue. Their role is filled on the JVM side by the `thirdparty/` package,
which compares against Jackson instead (see "Third-party comparison against Jackson" below).

The `staticreflect/` package benchmarks typed access to the corpus through the reflected
(Java analogue of C++26 static reflection) paths added for issue #6: an
`StdDeserializer` plan on an on-demand value, `JsonConverter.fromJson`, and a
`TypeReference` list. Each benchmark self-validates its typed result against an untyped DOM reference
of the same document.

## Benchmark data

The corpus lives in the `simdjson-data` repository. `twitter.json`, `numbers.json`,
`amazon_cellphones.ndjson` and `citm_catalog.json` already ship under `c++/jsonexamples`; the rest
(`gsoc-2018.json`, `random.json`) are downloaded on demand:

```bash
./gradlew downloadBenchmarkData
```

Resolution order for a data file (`BenchmarkData`):
1. `-DSIMDJSON_BENCHMARK_DATA_DIR=...` system property
2. `SIMDJSON_BENCHMARK_DATA_DIR` environment variable
3. `build/benchmark-data` (populated by the Gradle task)
4. `c++/jsonexamples`

All benchmark JVMs are launched with `-DSIMDJSON_BENCHMARK_DATA_DIR`, so the forked process finds
the same corpus.

## Running

```bash
# everything (defaults are short: 3 warmup + 3 measurement iterations of 1s)
./gradlew jmh

# a subset
./gradlew jmh -Pjmh.include='ParseBenchmark'

# longer run
./gradlew jmh -Pjmh.warmupIterations=5 -Pjmh.iterations=5 -Pjmh.timeOnIteration=2s -Pjmh.fork=2

# a specific benchmark method + parameters
./gradlew jmh -Pjmh.include='FromBenchmark.run' -Pjmh.args='...'
```

Results are written to `build/results/jmh/results.json` (JSON format by default).

The packaged suite is `build/libs/simdjson-jvm-jmh.jar`. It needs the vector module and native
access (the JVM launcher ignores manifest `Add-Modules`):

```bash
java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -jar build/libs/simdjson-jvm-jmh.jar KostyaBenchmark -wi 2 -i 3 -f 1
```

Validate the benchmarks through their public interfaces (faster than a JMH run):

```bash
./gradlew benchTest    # DOM vs on-demand agreement, param wiring, stats, perfdiff, baseline tool
```

## Correctness-checking benchmarks

Every workload benchmark validates its output against a reference implementation (usually the DOM
API) before timing, using the port of `json_benchmark/diff_results.h`. An implementation that
returns wrong results fails the benchmark instead of being reported as fast:

```
DiffResults.BenchmarkValidationException: result incorrect: ... reference: ...
```

## Third-party comparison against Jackson

The C++ repo fields its comparisons with `nlohmann_json` / `rapidjson` / `yyjson`. On the JVM the
de-facto baseline is **Jackson**, so `src/jmh/java/org/simdjson/benchmark/thirdparty/` compares
simdjson-jvm against it. Jackson 3 (`tools.jackson.core:jackson-databind`, version pinned in
`build.gradle.kts`) sits on the JMH/benchTest classpaths only — the published library never depends
on it. Both suites measure simdjson-jvm and Jackson inside one fork, so the throughput numbers are
directly comparable.

| Benchmark | Question it answers | Implementations (`impl` param) |
|---|---|---|
| `JacksonParseBenchmark` | full-document parse + read every scalar, `@Param file` over twitter/citm/gsoc/numbers | `simdjson_dom` (reference), `simdjson_ondemand`, `jackson_tree` (`ObjectMapper.readTree` + walk), `jackson_stream` (`JsonParser.nextToken()` loop) |
| `JacksonMaterializeBenchmark` | raw pipeline **without traversal**: bytes → each library's canonical model; arms cross-validated on root arity (`simdjson_dom` ↔ `jackson_tree`) | `simdjson_dom` (reference), `jackson_tree` |
| `JacksonTopTweetBenchmark` | the C++ `top_tweet` workload end-to-end (find max `retweet_count <= 60`, read text + author) | `dom`, `ondemand` (as in `TopTweetBenchmark`), `jackson_tree` (tree navigation), `jackson_pojo` (`readValue` into records — Jackson's flagship data-binding path) |
| `DomTraversalBenchmark` | *representation probe*: what does handing out an escaping `DomElement` per node cost, with parsing excluded from the timed region (see "what does the view-based DOM cost at traversal time?" below) | `viewsRecursive` (reference: foreach over `DomArray`/`DomObject`), `cursorPreorder` (`DomCursor`, stepped over raw tape slots) |

Why both a traversal suite and a traversal-free one: `JacksonParseBenchmark` exercises each
library's public read API per element, so simdjson-jvm's lazily-materialised DOM views are
charged at navigation time while Jackson pays for its eager graph build inside parsing instead —
representation, not only parse speed. `JacksonMaterializeBenchmark` removes that axis entirely:
each arm turns bytes into its model (tape build vs `readTree`) and consumes only O(1) root
metadata — the apples-to-apples pipeline measurement. Caveat for readers of `jackson_stream`: it
counts tokens without touching payloads, and Jackson decodes string/number content lazily, so it
acts as a structural-scan upper bound rather than an equal-work decode.

**What does the view-based DOM cost at traversal time?** Comparing `JacksonParseBenchmark`'s
`simdjson_dom` arm against `JacksonMaterializeBenchmark` attributes 3–16% of *whole-operation*
throughput to traversal, but that delta divides traversal cost by a denominator that is almost all
parsing, so it understates what a walk costs on its own. `DomTraversalBenchmark` parses once per
trial and times only the walk; both arms compute the identical leaf count and `setup()` aborts the
run if they disagree. JDK 25.0.4.1, Apple M2 Pro, `-f 2 -wi 5 -i 8`, same jar:

| document | views → cursor (ops/s) | speed | B/op views → cursor | GC runs (views / cursor) |
|---|---|---|---|---|
| citm_catalog.json | 2,199 → 5,675 | **2.58×** | 1,097,867 → 593 | 111 / ≈0 |
| twitter.json | 7,214 → 7,425 | +2.9% | 590,121 → 641 | 149 / ≈0 |
| numbers.json | 16,432 → 13,364 | **0.81×** | 400,056 → 641 | 189 / ≈0 |

The payoff is strongly shape-dependent, which is the honest reading:

* **Garbage is removed, not reduced** — 600–1800× less, and the cursor's residual ~640 B/op is its
  ancestor stack allocated once per cursor, independent of document size. Under sustained load that
  converts directly into young-GC work: the view arm took 111–189 collections per trial, the cursor
  arm none measurable.
* **Deep object graphs favour the cursor** (citm 2.58×): there the view walk spends most of its time
  building and discarding `KeyValuePair`/`DomObject`/iterator triples.
* **Wide scalar arrays do not** (numbers 0.81×): stepping carries a branch per element that a tight
  `DomArray` foreach does not, and TLAB bump allocation of short-lived views is genuinely cheap here.

So `DomCursor` is an addition for long-lived/reused traversals and allocation-sensitive serving paths,
not a replacement for `DomElement`: for a one-off sweep of a flat array the view API is still the
right call. Both stay supported, and the choice is now priced rather than assumed. Reproduce:

```bash
java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -jar build/libs/simdjson-jvm-jmh.jar DomTraversalBenchmark -f 2 -wi 5 -i 8 -prof gc
```

Fairness rules baked into these classes: inputs are prepared once per trial (padded buffers for
simdjson, exact-length byte arrays for Jackson — no memcpy counted for either side); parsers and
the `ObjectMapper` are built in `@Setup` and reused (steady state, format caches warm); every arm
computes the *same* quantity and non-reference arms are diffed against the simdjson DOM result in
`setup()`, so a fast-but-wrong implementation aborts the run rather than winning. Cross-library
agreement is additionally asserted outside JMH by `benchTest`
(`JacksonBenchmarkValidationTest`).

```bash
# just the Jackson comparison suite
./gradlew jmh -Pjmh.include='Jackson'

# pick @Param axes straight off the packaged suite instead of running every combination
./gradlew jmhJar
java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -jar build/libs/simdjson-jvm-jmh.jar JacksonParseBenchmark \
     -p impl=jackson_tree -p file=twitter.json -wi 3 -i 5 -f 1
```

Findings measured through these suites are recorded in
[`docs/perf/`](../../docs/perf/) — one file per finding, negative results included. This
file documents only how to run and interpret the benchmarks.

## Performance regression detection (perfdiff / checkperf)

Port of `c++/benchmark/dom/perfdiff.cpp` + `checkperf.cmake`. Compares two JMH result files and
fails when a benchmark regresses by more than 5%:

```bash
# 1. produce reference results (e.g. on main/upstream)
./gradlew jmh
cp build/results/jmh/results.json build/results/jmh/results-upstream.json

# 2. produce new results
./gradlew jmh --rerun-tasks

# 3. compare
./gradlew perfRegression
# or with explicit files / extra args:
./gradlew perfRegression -Pperfdiff.args="build/results/jmh/results-upstream.json build/results/jmh/results.json"
# exit code 0 = no regression, 1 = regression
```

The comparison logic is `RegressionReport`; the driver is `PerfDiff`. Both are also runnable
directly from the benchmark jar.

## Allocation diagnostics

Reproducible diagnostic behind [docs/perf/0002](../../docs/perf/0002-simd8-wrapper-allocation-tax.md):
a per-operation `Simd8` vector wrapper allocated one object per SIMD operation, so stage 1
allocated ~20-28x the input size.

```bash
java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -cp build/libs/simdjson-jvm-jmh.jar \
     org.simdjson.benchmark.diagnostic.AllocationDiagnostics twitter.json 1000
```

It prints allocation per operation (raw `ByteVector` = 0 B/op) and compares a stage-1
classification chain wrapper-free against wrapped. The measured figures, their provenance and
the outcome of the de-allocation are in the finding file rather than here.

## Comparing against the C++ baseline

The suite can compare against the C++ reference implementation on the same hardware. It ships a
small C++ DOM-parse driver and a comparison tool:

```bash
# build + run the C++ baseline (singleheader; macOS SDK fallback handled)
./gradlew cppBaseline

# run the Java parse benchmark, then compare
./gradlew jmh -Pjmh.include='ParseBenchmark.parse$'
./gradlew compareToCpp
```

`compareToCpp` prints each file's C++ GB/s, Java GB/s and the Java/C++ ratio. On an Apple M-series
host the port measured 0.07–0.20x the C++ baseline (twitter 0.08x, citm 0.09x, gsoc 0.10x,
numbers 0.20x), which is the expected ballpark for a Vector API port versus hand-tuned C++.

The driver is `src/jmh/cpp-baseline/bench.cpp`, the runner `run-baseline.sh`, and the comparison
`org.simdjson.benchmark.baseline.CppBaselineComparison`.

## Profiling

```bash
# Java Flight Recorder
./gradlew jmhProfileJfr            # writes build/jfr/jmh-<pid>.jfr (one per JVM)
# JMH's built-in profilers (GC, stack, perfasm where supported)
./gradlew jmh -Pjmh.profilers=gc,stack
```

JMH propagates the host JVM options to the forked benchmark JVM, so a plain filename would be
written by two JVMs at once and produce a corrupt recording. The task therefore uses `%p` (the JVM
pid) in the filename: `jmhProfileJfr` leaves a valid recording per process in `build/jfr/`
(inspect one with `jfr summary build/jfr/jmh-<pid>.jfr` or `jfr print`).

`gc` is the profiler to use for the "no excessive GC pressure in hot paths" check.

For *where* the bytes and cycles go, `gc` reports a total but no call site. async-profiler
(`brew install async-profiler`) attaches to a running fork and gives per-site attribution; run the
packaged jar with a long measurement phase and attach by pid in another shell:

```bash
# terminal 1: a single arm, warm then steady for two minutes
java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -jar build/libs/simdjson-jvm-jmh.jar JacksonParseBenchmark \
     -p impl=simdjson_dom -p file=twitter.json -wi 10 -w 1s -f 1 -i 120 -r 1s

# terminal 2: wait out the warmup, then sample the steady state (needs asprof >= 4: attach by pid)
asprof -e cpu   -d 20 -o collapsed -f /tmp/cpu.collapsed <pid>
asprof -e alloc -d 20 -o collapsed -f /tmp/alloc.collapsed <pid>
```

In collapsed format each line is `frame;frame;…;leaf count`, so the last field is the sample count:
sum it over lines whose leaf matches for self time, or over lines merely containing a method for its
inclusive share (`-o flamegraph` writes an interactive HTML tree instead if you prefer clicking). This
is how the `TapeType.fromTag` clone was localised (22.8% CPU, 59.9% of bytes in a DOM walk) — neither
`-prof gc` nor JFR call sites made it obvious.

## Vector API lane width

`org.simdjson.benchmark.vector.VectorWidth` reports the effective width:

```bash
java --add-modules=jdk.incubator.vector -cp build/libs/simdjson-jvm-jmh.jar \
     org.simdjson.benchmark.vector.VectorWidth
# vector width: preferred=128 bits (byte=128, short=128, int=128, float=128), requested=auto (JVM default)
```

The port uses `ByteVector.SPECIES_PREFERRED` throughout (`Simd8`), so the JVM picks the widest
supported species. To compare widths, set `-Djdk.incubator.vector.VECTOR_BITS=128|256|512` in the
benchmark JVM args and re-run `Stage1Benchmark` / `ParseBenchmark`:

```bash
./gradlew jmh -Pjmh.include='Stage1Benchmark' -Pjmh.args='-jvmArgs -Djdk.incubator.vector.VECTOR_BITS=256'
```

`VectorWidth.report()` is printed by the tests so each CI run records the width actually in use.