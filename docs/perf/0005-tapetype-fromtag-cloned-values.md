# 0005. `TapeType.fromTag` scanned `values()`, cloning the enum array per element

- Status: landed
- Area: DOM navigation (tape decoding)
- Commit: `79ffa56` (`perf(dom): index tape types by tag instead of scanning values() (#4)`)
- Host: Apple M2 Pro, JDK 25.0.4.1, single fork, `-prof gc`, suites `JacksonParseBenchmark` /
  `JacksonMaterializeBenchmark`
- Provenance: figures transcribed from the commit body, which reproduced the profiler output and the
  JMH invocations it measured

## Symptom

The traversal arm of the Jackson comparison showed simdjson-jvm building a DOM far more expensively
than the tape itself warranted. async-profiler localised it to `TapeRef.tapeRefType()`, which decoded
every tape entry through `TapeType.fromTag` — and `fromTag` scanned `TapeType.values()`.

`Enum.values()` clones the enum's backing array on **every call**, so each element visited during a
DOM walk paid a linear scan plus ~72 B of garbage. On a `twitter.json` DOM walk that measured
**22.8% of CPU samples and 59.9% of allocated bytes**: 5.2 MB of allocation for a 632 KB document —
where Jackson's entire tree build for the same document costs 1.56 MB. The port's headline property
(zero-copy, allocation-light navigation) was being spent inside a method called once per element.

## Fix

A 256-entry tag table: constant time, no allocation, identical answers. The `(tag >>> 8) == 0` guard
preserves the old equality semantics exactly — an out-of-range tag still yields `null` rather than
aliasing onto the constant that happens to own its low byte.

## Measured (`simdjson_dom` arm of the traversal suite)

| corpus | ops/s | allocation |
|---|---|---|
| twitter.json | 450 → **545** | 5,231 → **2,100** kB/op |
| citm_catalog.json | 225 → **254** | 13,166 → **4,324** kB/op |
| numbers.json | 1,917 → **2,519** | 1,841 → **401** kB/op |
| gsoc-2018.json | within fork noise | 6,625 → **2,256** kB/op |

Control that rules out general timing drift: the pipeline-only arm
(`JacksonMaterializeBenchmark`, see [0001](0001-jackson-baseline-and-axis-decomposition.md)) stayed at
~810 ops/s and decodes one tag per document, so the win is traversal-specific, as expected.

## Correctness pin

`TapeTypeTest` asserts exhaustive agreement with a brute-force scan over all 256 byte tags,
uniqueness of the C++ discriminator characters, `null` for out-of-range tags, and an 8 B/call
allocation budget (the scan cost 72). That last assertion was verified to **fail against the
previous implementation**, so it actually pins the behaviour rather than passing vacuously.
`test` + `benchTest` stayed green at 1185 tests.

## Lesson for next time

An accessor called once per element is not too trivial to allocate in: `Enum.values()` cloning is a
classic JVM example. And `-prof gc` alone was not enough — it reports a total without a call site,
which is why this stayed invisible until the async-profiler attach recipe in
[`src/jmh/BENCHMARKS.md`](../../src/jmh/BENCHMARKS.md) (Profiling) attributed the bytes to a method.
Related failure mode, five layers away: [0002](0002-simd8-wrapper-allocation-tax.md).
