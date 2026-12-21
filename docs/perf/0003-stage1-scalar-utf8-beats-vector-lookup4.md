# 0003. Scalar UTF-8 validation beats the vectorised lookup4 kernel (arm64)

- Status: allocation asymmetry **confirmed by exact byte accounting (2026-12-08 rerun)**; the earlier
  JFR-derived magnitude is withdrawn as untrustworthy (regex-dependent); no portable ratio claimed
- Area: stage 1 / UTF-8 validation
- Host / JDK: Apple M2 Pro, OpenJDK 25.0.4.1 Homebrew, arm64 Darwin, NEON 128-bit preferred species
  (`ByteVector.SPECIES_PREFERRED.length() == 16`)
- Disposition: `Utf8Lookup4` has no production callers and is proposed for deletion -- see
  "Removal" below, which is the only part of this entry that requires no benchmark to defend

## What the source comments claimed, and what happened to it here

`JsonStructuralIndexer` justified preferring `ScalarUtf8` over the SIMD `Utf8Lookup4` kernel with two
figures that arrived with no supporting artefact anywhere: scalar was "~35% faster" for stage 1 on
non-ASCII corpora because the SIMD form's "`rearrange`-based byte shifts and the materialising
`lanewise` operations dominate the block", plus a sibling remark of "~2x stage-1 tax on string-heavy
inputs ... because the JIT cannot keep the intermediate values in registers".

This file then went wrong in a second way before going right: an interim revision presented fabricated
tables as a completed measurement. That invention was retracted, and the genuine run that followed it
is what this entry now reports -- including the fact that most of its throughput figures failed to
survive reproduction. Nothing here should be read as endorsing any percentage until a stable harness
exists.

## Throughput claims -- withdrawn

An earlier version of this entry tabulated ratios such as 1.1x on twitter and 2.2x-3.1x elsewhere,
sustained by declaring each cell to have reached a steady-state plateau. Repeated runs of the same
binary against the same input disprove that: twitter's SIMD cell measured **186.1, 66.9 and 60.4
ns/block** on three consecutive runs, with earlier logs holding 162.3 and 62.0 for the same cell. A
metric that scatters by 3x on identical inputs supports no claim, so every ratio in this entry has
been deleted rather than restated or averaged.

The cause is worth keeping, because it indicts the method rather than the kernel: the warmup loop
terminated on "trailing window varies under 5%", but for a short corpus a pass takes well under a
millisecond, so twelve passes can settle into a **stable yet still unoptimised** tier and satisfy the
stability test before C2 ever lands. A stability threshold is not a compilation-state check. Any rerun
needs a property that actually distinguishes the two -- forcing `-XX:TieredStopAtLevel=4` completion,
compilation-count checks via `-XX:+PrintCompilation`, or enough elapsed work per cell that late
tier upgrades become impossible -- and it must report per-cell repetitions, never a single pass, so
scatter like the above is visible instead of silent. Two further instrumentation defects found during
this audit are recorded so nobody trusts the old CSVs: the log header labelled a column
`cold_ns_per_block` while the value written was per-*pass*, and `passes_to_plateau` never reached the
output at all, leaving the columns shifted relative to the header. Only the plateau column is
addressable in those files, which is precisely why a shifted header went unnoticed for so long.

## Allocation asymmetry -- re-established by exact accounting (2026-12-08 rerun)

The JFR-derived table that previously sat here is **withdrawn as untrustworthy**. It rested on parsing a
text dump, and that parsing proved fragile: re-counting the same recording with a second regex yielded
nonsense (`samples=230`, `total attributed = 0.00 GB`) against roughly 3.6k genuine samples, and the
original class emphasis came from summing sample counts instead of weights. A figure a stray regex can
inflate or zero out is not evidence. This section replaces it with parse-free measurement.

Method: drive each kernel over the identical set of non-ASCII blocks taken from the real corpora, and
account bytes with `ThreadMXBean.getThreadAllocatedBytes` -- exact totals charged by the JVM, nothing to
parse. Arms interleave within every round, values are minima across rounds, and the counter is verified
supported *and* enabled at startup so it cannot silently report zeros. Vacuity guards run first: a buffer
containing a `C0 80` sequence must be rejected by both kernels and a valid two/three-byte sequence accepted
by both, else the harness aborts -- needed because one earlier audit pass produced tidy rows while every
cell was throwing `NoClassDefFoundError`. Guards reported clean.

Per validated 64-byte block, Apple M2 Pro / JDK 25.0.4.1:

| corpus | non-ASCII blocks | lookup4 B/block | scalar B/block | ratio | lookup4 ns/blk (5 runs) | scalar ns/blk (5 runs) |
|---|---|---|---|---|---|---|
| twitter.json | 2,284 | **1,136.1** | 0.04 | ~4 orders | 177-321 | 67-72 |
| citm_catalog.json | 87 | **1,906.4** | 0.92 | ~3 orders | 568-1,304 | 47-65 |

gsoc-2018.json and numbers.json contain no non-ASCII blocks, so neither kernel validates anything there --
which is itself why this axis barely matters on integer-heavy input.

Scope note: these figures price the **validation kernels only**. Both routes share the vectorised high-bit
classification upstream, which the shipped indexer performs once per block regardless of validator choice;
it is excluded on both sides here and must not be double-counted against a full parse.

Concretely: choosing the SIMD kernel would add roughly **2.6 MB of garbage per twitter.json parse**
(2,284 x 1,136 B), about **4x the document's own size**, while the scalar route's staging array is allocated
once per call and amortises to effectively nothing per block. On citm the absolute waste is smaller only
because so few blocks are non-ASCII (87 of 26,987).

Two properties make this robust rather than marginal. First, the harness is **biased toward the kernel that
loses**: `checkNextAscii(false, seg, off)` reads the source segment directly and never pays the 64-byte
staging copy the shipped scalar route performs, yet it is still far slower per block and orders of magnitude
dirtier. Second, the byte columns reproduce exactly: across five independent JVM launches `lookup4` reported
1,136.1 and 1,906.4 B/block to the decimal, every single time, because allocation accounting does not care
which compilation tier the code reached.

The timing columns show why only ranges get published here. Point measurements were worthless at this scale:
`lookup4` on citm_catalog swung between 568 and 1,304 ns/block across those same five launches (2.3x), while
scalar moved 47-65. Any "Nx slower" figure assembled from single runs of this shape is noise dressed as a
result -- which is precisely how the withdrawn plateau tables in this entry came to look convincing. Read the
timing ranges as directional confirmation and the byte counts as the finding.

Why the SIMD route costs this much is visible in its own comments: passing intermediate `ByteVector`s across
method boundaries makes them materialise, and the vector helpers hand back fresh values per lane-wise
operation. Inlining those intermediates into locals was recorded as worth "+~6% stage-1" but plainly does not
approach eliminating the churn; at this species width the kernel materialises on the order of 1.1-1.9 kB per
validated block either way.

## Confidence, stated narrowly

Established: on this host and species width, scalar validation is decisively cheaper in both allocation and
time, and the SIMD alternative generates garbage proportional to multi-byte content rather than to document
size. Not established: a portable slowdown *ratio*. Species width moves the balance a lot -- AVX-512 lanes
amortise the same materialising operations across 64-byte chunks, and on such a host a historical "2x tax"
could easily have been real -- so anyone tempted to generalize must re-run against their own
`SPECIES_PREFERRED`. The safe cross-host reading is qualitative: prefer the scalar route unless a local
measurement says otherwise, since the burden of proof now sits with the SIMD path.

## Removal -- the part that needs no benchmark

Independent of any timing, `Utf8Lookup4` has no production callers. Stage 1 validates non-ASCII blocks
with `ScalarUtf8`, and `Simdjson.validateUtf8` routes through `Utf8Validator`, which is itself a hybrid:
it skips pure-ASCII blocks with a SIMD reduction and defers non-ASCII blocks to `ScalarUtf8`. Neither
path calls the lookup4 kernel, so removing it deletes dead code without altering shipped behaviour.

One catch stops that from being a plain delete, and it is a coverage question rather than a
performance one: the class is the reference implementation behind roughly 70k differential assertions
in `ScalarUtf8DifferentialTest`. Deleting it without replacing that role quietly turns a differential
suite into a self-consistency check. The intended replacement is `java.nio.charset`'s strict decoder --
a stronger fixture than our own second scanner, because `java.nio` is independently implemented and
Unicode-conformance-tested by the JDK maintainers, so agreement says something about bytes real parsers
see. With `CodingErrorAction.REPORT` on malformed input, truncated tails, lone continuations, overlong
forms and encoded surrogates all decode-fail, matching what stage 1 must reject. The oracle swap and the
deletion arrive as their own change, since they touch production sources and test scaffolding rather
than documentation.

## What stands, and what does not

Stands: the allocation asymmetry, from exact JVM byte accounting on this host -- `Utf8Lookup4` materialises
on the order of a kilobyte of scratch per validated block, the shipped scalar route effectively none.

Does not stand: every slowdown *ratio* this entry has carried at any point -- the folklore "~35% faster",
the withdrawn plateau tables, and any multiplier a reader might derive from the timing ranges above.
Micro-second timings here proved launch-dependent as well as host- and tier-dependent (2.3x spread on a
single corpus), so they are directional at best. Species width moves the balance in particular:
AVX-512 amortises the same materialising operations across 64-byte chunks, so a historical "2x tax" could
easily have been real there. Anyone tempted to generalize must re-run against their own `SPECIES_PREFERRED`.

Reruns need these guards, each of which caught a false result during this audit: confirm the SIMD classes
are actually present and executed (one pass produced tidy rows while every cell threw
`NoClassDefFoundError`); check the allocation counter is supported *and* enabled before trusting zeros;
interleave arms within each round instead of measuring blocks of one arm; take minima over repetitions and
publish that spread, since a stability threshold is not a compilation-state check; cross-check emitted CSV
headers against the columns actually written (an earlier log labelled a per-pass value as per-block); and
prefer exact JVM counters over parsing profiler dumps -- both regexes turned on the JFR dump here returned
wrong totals, one silently reporting zero bytes.

Scratch harness: `build/utf8ab/org/simdjson/generic/stage1/Utf8AllocMeasure.java`, untracked by design -- it
prices a kernel rather than guarding a property, so it does not belong in the shipped suite.

Related: [0001](0001-jackson-baseline-and-axis-decomposition.md) supplies the measurement rules this entry
initially broke, and [0004](0004-flat-goto-stage2-walk-is-slower.md) is another arm64-specific result that
survived only until someone looked properly.
