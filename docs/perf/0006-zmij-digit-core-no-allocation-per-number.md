# 0006. Shortest-decimal rendering allocated per formatted number

- Status: landed — **no JMH delta was recorded**, so this file documents the change and the
  measurement still owed to it
- Area: internal / double formatting and serialization
- Commit: `b425fab` (`perf(internal): adopt Zmij digit core, allocate nothing per number (#5)`)
- Provenance: rationale transcribed from the commit body; the commit recorded neither host/JDK nor any
  benchmark figures, unlike its neighbours on this list

## What changed

Two separable things, which the commit bundled:

1. **Digit core.** The Dragonbox-based shortest-decimal folding was replaced by a port of Victor
   Zverovich's [Zmij](https://github.com/vitaut/zmij) digit core (itself based on Schubfach and on
   Xiang JunBo's yy/xjb variant). See
   [`Zmij`](../../src/main/java/org/simdjson/internal/Zmij.java) for the correctness notes carried over
   from upstream.
2. **Allocation.** Rendering stopped allocating per formatted number: digits compose into a reusable
   UTF-16 window that appends straight into the destination builder, and column alignment
   (fractured/table output) now *sizes* the rendered text instead of building it in order to measure
   it — so the pre-serialize pass allocates nothing either.

## Measurement still owed

The change shipped with a dedicated micro-benchmark,
`org.simdjson.benchmark.numbers.DoubleFormatBenchmark`, but no captured result:

```bash
./gradlew jmh -Pjmh.include='DoubleFormatBenchmark' -Pjmh.profilers=gc
```

Record here, with host, JDK and iteration counts: throughput per formatted value, allocation per op
(expected 0 for the rendering path — that half of the change is a structural guarantee, not a tuning
result), and the DOM-side effect on number-heavy corpora via `JacksonMaterializeBenchmark`
(`numbers.json`) and `JacksonParseBenchmark`.

Until that run exists, do not quote a speedup for this change; the defensible statement is
"rendering no longer allocates per number, and the digit core was swapped for one with an upstream
correctness argument". Whether the digit-core swap moved throughput at all on a NEON 128-bit host is
unknown.

## Why keep a file with no numbers

So that nobody re-litigates the swap on vibes, and so the missing measurement is visible instead of
implied. If a future run shows the digit-core swap was neutral or negative while the de-allocation was
the real win, record that as a **new** numbered file and mark this one `superseded by NNNN` — see the
[conventions](README.md#conventions).

Related: [0002](0002-simd8-wrapper-allocation-tax.md) and
[0005](0005-tapetype-fromtag-cloned-values.md) are the other two places where per-item allocation, not
arithmetic, turned out to be the cost.
