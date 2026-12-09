# 0006. Shortest-decimal rendering allocated per formatted number

- Status: landed, **and now measured** (2026-12-08, paired trees -- results below)
- Area: internal / double formatting and serialization
- Commit: `b425fab` (`perf(internal): adopt Zmij digit core, allocate nothing per number (#5)`)
- Provenance of the original entry: rationale transcribed from the commit body, which recorded neither
  host/JDK nor benchmark figures. The numbers below come from a benchmark executed specifically to
  close that gap; they did not exist when this file was written.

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
   it -- so the pre-serialize pass allocates nothing either.

## Measured

Method: two worktrees around exactly this commit -- parent `79ffa56` (Dragonbox side) and `b425fab`
(Zmij side) -- which excludes the intervening key-decoding PR from both sides, unlike comparing against
current `main`. `DoubleFormatBenchmark` (added by `b425fab`) copied unchanged into the older tree. One
fork, 3 warmup + 4 measurement iterations of 500 ms, `-prof gc`; three rounds per variant, ordering
alternated between variants to surface drift; medians reported. Apple M2 Pro, JDK 25.0.4.1.

Units first, because mixing them would mislead: `builderAppendsDoubles` is annotated
`@OperationsPerInvocation(COUNT)` with `COUNT = 4096`, so its figures are **per formatted value**; the
two table lanes carry no such annotation and report whole-invocation cost, which is dominated by
parsing and layout rather than by digit generation.

| lane | unit | Dragonbox | Zmij | change |
|---|---|---|---|---|
| `builderAppendsDoubles/prices` | ns per value | 59 | 47 | -20.8% (noise-limited, see below) |
| `builderAppendsDoubles/mixed` | ns per value | 82 | 55 | **-32.7%** |
| `builderAppendsDoubles/random` | ns per value | 121 | 56 | **-53.6%** |
| `builderAppendsDoubles/prices` | B per value | 231 | 32 | **-86.3%** |
| `builderAppendsDoubles/mixed` | B per value | 232 | 32 | **-86.1%** |
| `builderAppendsDoubles/random` | B per value | 318 | 47 | **-85.2%** |
| `compactArrayOfDoubles` prices/mixed/random | us per op | 400 / 419 / 438 | 368 / 361 / 389 | -8.0 / -13.9 / -11.2% |
| `fracturedTableOfDoubles` prices/mixed/random | us per op | 398 / 415 / 451 | 368 / 361 / 386 | -7.7 / -13.2 / -14.4% |
| table lanes, allocation | B per op | ~0.96M / 0.99M / 1.08M | ~0.82M / 0.83M / 0.87M | -14.1 / -16.1 / -19.6% |

Both open questions this file recorded are now answered:

1. **Did rendering stop allocating per number?** Yes, and the residual is accounted for rather than
   hand-waved. ~32 B/value left in the builder lane matches the destination buffer allocated once per
   operation at `initialCapacity = 24 * COUNT` characters, i.e. 24 B/value when amortised across
   `COUNT` appends; the `random` corpus rises to ~47 B/value because its 17-significant-digit
   renderings overflow that capacity and force growth copies. Bytes belong to the output buffer, not to
   digit generation.
2. **Was the digit-core swap itself worth anything?** Directionally yes, and the *ordering* of the effect
   is the robust part: the gain grows as the digits get harder (prices < mixed < random), which is what a
   cheaper digit core predicts. The magnitudes -- up to **-53.6%** on 17-digit values, -32.7% on mixed,
   -8..-14% in the whole-invocation lanes -- come from rounds within single launches (see Noise and
   limits), so treat them as directional rather than as settled effect sizes, and note that reading a
   per-value figure against a whole-invocation figure invents contradictions that are not there.

## Noise and limits

Precision here is bounded by what was actually repeated, so it is worth naming exactly: every spread quoted
below is *round-to-round within a launch*, and these arms were never relaunched as separate JVMs. That is a
real limitation on the timing columns, because comparable probes on this machine have shown unchanged code
varying more than twofold between launches at microsecond scale
([0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md)). The allocation columns do not share that weakness
-- they are counters, insensitive to compilation tier -- and carry the finding, while every percentage below
that ends in "ns" or "us" should be read as directional and of the right order rather than as a settled
effect size. Within the runs taken, byte ratios were rock-stable and timings less so:
`builderAppendsDoubles/prices` alone showed a 12% own-build spread, which is why its -20.8% is quoted as
"some tens of percent". Single host (Apple M2 Pro), single JDK (25.0.4.1), one fork, fixed seeds per corpus,
no multi-fork or cross-launch modelling; nothing here transfers to other lane widths or JIT versions.

Two frames, one result. The builder lane's -53.6% **latency** is +115.5% **throughput** (2.16x) on these
same medians -- both frames inheriting the single-launch caveat above -- so a "~2x digit core" note and this
table's "-53.6%" describe the identical finding, while
the table lanes' ~+8..17% throughput belongs to whole invocations dominated by parsing and layout.
Reading a per-value figure against a whole-invocation figure, or latency against throughput, invents a
discrepancy that does not exist: a review summary of this finding did exactly that, mistaking the builder
lane's +115.5% for a rival "+100%" claim contradicted by "+11%", when both percentages are derived from
these very medians. Carry the unit and the scope with every percentage.

Reproduce:

```bash
git worktree add --detach .agents/worktrees/zmij-pre 79ffa56     # parent of b425fab
git worktree add --detach .agents/worktrees/zmij-post b425fab    # the change itself
cp .agents/worktrees/zmij-post/src/jmh/java/org/simdjson/benchmark/numbers/DoubleFormatBenchmark.java \
   .agents/worktrees/zmij-pre/src/jmh/java/org/simdjson/benchmark/numbers/
# then, in each tree:
SIMDJSON_BENCHMARK_DATA_DIR=$PWD/c++/jsonexamples ./gradlew jmhJar -q
java --add-modules=jdk.incubator.vector -jar build/libs/*-jmh.jar DoubleFormatBenchmark \
     -f 1 -wi 3 -w 500ms -i 4 -r 500ms -prof gc -rf json -rff out.json
```

## Why this entry existed before it had numbers

It was written as an explicit gap marker rather than implied competence: the commit shipped a benchmark
but captured no result, so the entry said so and named the run still owed. Had it quietly repeated the
commit's phrasing as fact, the next reader would have had no way to tell a measurement from a promise --
which is exactly the failure mode [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md) demonstrates,
where a directionally right comment quoted a magnitude off by twenty times.

If a future run contradicts these numbers on other hardware, record that as its own entry and mark this
one superseded -- see [conventions](README.md#conventions); do not overwrite a dated measurement.

Related: [0002](0002-simd8-wrapper-allocation-tax.md) and
[0005](0005-tapetype-fromtag-cloned-values.md) are the other two places where per-item allocation, not
arithmetic, turned out to be the cost.
