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

## Re-measured in isolation (2026-12-08, Apple M2 Pro, JDK 25.0.4.1)

An isolated three-arm harness (`build/tapetype-ab/`) drove identical fixed-seed tag streams through the
shipped O(1) table, a pre-revision linear scan over `values()` (calling it exactly as the old loop did,
so any clone would land inside the timed region), and a scan over a cached array isolating scan cost
from clone cost. Arms shared one process, order alternated each round, and warm-up iterated until the
trailing median settled (<2%). Tags included out-of-range values so the miss/null path present in both
implementations was exercised equally. Per-lookup: **shipped 2.00 ns, values()-scan 4.22 ns (2.11x)**.

Those nanosecond figures are medians from a *single launch* of an isolated harness whose sources are no
longer retained, so they establish the order of magnitude and the direction -- the table lookup is cheaper
than scanning thirteen constants -- not an effect size. Comparable probes on this machine have shown
microsecond timings varying more than twofold between launches of unchanged code
([0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md) had to publish its timings as ranges for that
reason), so the load-bearing observations below are the allocation counts, which are deterministic.

The substantive finding is about the CLONE, not the scan: **both SIMD-scan arms allocated 0.00 B/op**,
meaning escape analysis scalar-replaced the array `values()` returns -- it never materialized at all.
The whole penalty attributed above goes to the linear search, which is the reverse of the emphasis in
this file's original text. An additional sanity signal: in this shape the clone-and-scan arm came out
*cheaper per lookup* than the cached-array arm (4.22 vs 5.95 ns), an ordering that is physically
impossible if both were compiled alike -- the array-allocating arm does strictly more work. Read it as
the two lambdas being optimized differently (the allocating form letting the JIT specialize the loop)
rather than as evidence the clone is free; the load-bearing observation is the 0.00 B/op, not that
split.

### What this does NOT mean

It does not overturn the original result. Two reasons:

- The measurement is in isolation: a tight loop over 13 constants is close to the most favorable case
  for escape analysis. In production `fromTag` sits inside a much larger frame, whose register pressure
  and inlining decisions can defeat the scalar replacement that succeeded here. To know whether the
  allocation actually vanished in situ requires measuring the pipeline, not the lookup.
- The historical figures predate this host/JDK pair, so they measure a different compilation regime.
  They are not "wrong"; they describe what was measured at the time.

Conclusion: on this host the O(1) table lookup is the right shape, and where its advantage comes from is
the durable part -- removing the linear scan, not avoiding an allocation. The "~2x cheaper per call"
multiplier should be read as directional only: it comes from the single-launch medians above, and repeat
launches were not captured because the harness was transient (`build/tapetype-ab/`, since removed; nothing
is cited from it that is not a count or a direction). Whether `values()` still allocates under real
production inlining stays open until re-measured in-pipeline.

## Lesson for next time

An accessor called once per element is not too trivial to allocate in: `Enum.values()` cloning is a
classic JVM example. And `-prof gc` alone was not enough — it reports a total without a call site,
which is why this stayed invisible until the async-profiler attach recipe in
[`src/jmh/BENCHMARKS.md`](../../src/jmh/BENCHMARKS.md) (Profiling) attributed the bytes to a method.
Related failure mode, five layers away: [0002](0002-simd8-wrapper-allocation-tax.md).
