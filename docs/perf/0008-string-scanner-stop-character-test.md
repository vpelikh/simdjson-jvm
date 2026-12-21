# 0008. One stop-character test per chunk in the string scanner

- Status: landed (#9), re-measured against merged `main` in the replication table below
- Area: stage 2 / string unescaping (`BackslashAndQuote.scan`, `StringParsing.parseString`)
- Host: Apple M2 Pro (12 cores, NEON 128-bit species), JDK 25.0.4.1, aarch64
- Suite / invocation: `JacksonMaterializeBenchmark -p impl=simdjson_dom` — pipeline-only arm, so no
  traversal or representation cost is mixed in
  ([0001](0001-jackson-baseline-and-axis-decomposition.md)'s rule), `-f 1 -wi 5 -w 1s -i 8 -r 1s`
- Provenance: measured for this change. Baseline and patched jars were run back to back per round
  with the **order alternated** between rounds, and every score below was captured to
  JMH CSV output kept locally under `build/ab/results/` rather than transcribed off a terminal
- Profiling method: async-profiler attach recipe from
  [`src/jmh/BENCHMARKS.md`](../../src/jmh/BENCHMARKS.md) (Profiling), 25 s on the steady-state phase

## What the kernel did before

For every string, `scan` computed **two** bitmasks per 16-byte lane — one for `'\'`, one for `'"'` —
over its whole 32-byte window and only returned after examining all of it. On AArch64 there is no
mask-to-GPR `movemask`, so each `VectorMask.toLong()` materializes the predicate through memory.
Consequences for the common case (a key or short value whose terminating quote sits inside the first
16 bytes): four mask extractions plus two destination stores, three quarters of which cannot possibly
change the result. `parseString` also re-scanned the tail of the window after every escape.

async-profiler sized the target: `StringParsing.parseString` was **34.4%** of samples inclusive on
`gsoc-2018.json` against a much smaller share on key-dominated corpora — i.e. the cost tracked average
string length, not structural density.

## The fix

Merge the two comparisons into a single vector mask (`Simd8.eqAnyToBitmask`) and return at the first
chunk holding a stop character. Determining *which* of the two characters it was costs one scalar byte
load, and only on an iteration that finds something: a membership hit can only be one of the two
characters, so taking the lowest set bit reproduces the C++ `has_quote_first` / `has_backslash` branch
structure exactly, including escapes that straddle the chunk boundary. Bytes past the reported index
were never read out of the destination — the unescaped length comes from the index alone — so skipping
those stores is safe, and it also stops reading past the end of short strings.

## Measured

*Baseline here was the pre-key-decode tree; the figures were re-measured against current `main` under*
*[Replication against merged main](#replication-against-merged-main-2026-12-21)* -- quote that table, not this one.

Means of two alternating rounds; per-round score ± JMH 99.9% confidence interval. Pipeline arm, ops/s:

| corpus | baseline | patched | delta |
|---|---|---|---|
| gsoc-2018 (long prose values) | 258.7 (258 ± 9, 260 ± 4) | **278.2** (278 ± 6, 278 ± 9) | **+7.5%** |
| twitter (short keys + values) | 787.6 (803 ± 12, 772 ± 20) | 805.6 (812 ± 11, 799 ± 24) | +2.3% |
| citm_catalog | 410.9 (408 ± 7, 413 ± 6) | 414.7 (412 ± 13, 417 ± 6) | +0.9% |

An independent earlier pass over the same change (different host load, `-wi 6 -i 10`) gave +6.6% on
gsoc, +4.2% on twitter, +1.9% on citm, and left `numbers.json` — which has no strings to copy — flat
inside noise. Read together: the gain is **solidly concentrated where strings are long**, and on
key-dominated corpora the per-round scatter (± 12–24 ops/s under a ~5 average machine load on 12
cores) is of the same order as the effect, so treat twitter/citm as small-positive rather than claimed
percentages. `numbers.json` acts as the control that rules out general timing drift.

Attribution on the string-heavy corpus (steady state, 25 s, `%` of samples):
`StringParsing.parseString` inclusive **34.4% → 29.5%** (leaf 33.9% → 29.1%). Frames elsewhere moved by
a couple of points as the total work shrank; only the string-path share should be read from this.

## Replication against merged main (2026-12-21)

Re-run after PR #8 landed, so the baseline is current `main` rather than the pre-key-decode tree the table
above used. Two jars built from the same toolchain state (`abe664a` baseline vs this branch), **three
independent JVM launches per arm** with arm order alternated between rounds, `-p impl=simdjson_dom`,
whole-parse throughput (ops/s; medians, per-launch values in parentheses):

| corpus | baseline | patched | Δ (median of per-launch) | launch spread |
|---|---|---|---|---|
| gsoc-2018 (long prose values) | 263.4 (262.2, 263.4, 272.4) | 283.9 (282.7, 283.9, 286.9) | **+8.3%** (+3.8, +8.3, +8.9) | 5.1pp |
| twitter.json (short keys+values) | 811.6 (798.9, 811.6, 821.1) | 842.1 (835.6, 842.1, 845.9) | +4.2% (+2.6, +4.2, +4.6) | 2.0pp |
| citm_catalog.json | 417.5 (411.9, 417.5, 423.9) | 424.4 (421.7, 424.4, 434.7) | +2.4% (+1.7, +2.4, +2.6) | 0.9pp |
| numbers.json (**control**) | 3046.9 (3027.2, 3046.9, 3048.0) | 3054.5 (3052.2, 3054.5, 3061.7) | +0.5% (+0.2, +0.5, +0.9) | 0.7pp |

Deltas above are the **median of per-launch ratios**, computed inside each matched launch pair; the
ratio-of-medians variant gives +7.8% / +3.8% / +1.7% / +0.2% for the same four rows. Both are
listed because on citm_catalog they diverge (+1.7% vs +2.4%) purely from launch ordering, which is itself the
signal that its effect sits at the noise floor. Do not quote either without the spread.

What survives replication: **the direction and the concentration**. Every launch on every corpus is positive,
string-heavy `gsoc-2018` leads by several points, and the scalar `numbers.json` control stays flat -- which is
what rules out general timing drift. What does not survive: any precise percentage on the key-dominated
corpora. Their launch spreads (2.0pp and 0.9pp) are the same order as their effects (+4.2%, +2.4%),
and the box was **not idle** during these runs (load average 2.9–3.3 on 12 cores; paired arithmetic cancels
level shifts between arms but cannot remove contention). Honest reading: gsoc is solidly real, twitter/citm
are small-positive at roughly the noise floor, and `+4.2%` or `+2.4%` are point estimates carrying about
±2pp -- re-measure on a quiet machine before quoting them anywhere consequential.

Recorded plainly because a single launch per arm would have been enough to flip citm's sign in the unlucky
direction: three paired launches with alternating order is the minimum that makes even these small deltas
reportable, and it is why the table lists every launch instead of only a mean.

## Correctness pin

- New boundary sweep in `StringParsingTest`: terminator, simple escape, escaped backslash, BMP escape and
  surrogate-pair escape at **every offset 0..96**, straddling both the 16-byte chunk edge and the
  32-byte window edge.
- `test` green (1181 cases) and `benchTest` 15/15 with the JSON corpus wired up. The one
  `MinifyPrettifyCorpusTest` failure observed with a hand-assembled simdjson-data master checkout
  reproduces **identically with this change stashed**, i.e. it is a corpus-revision mismatch, not a
  regression. Recorded so nobody re-derives it.

## Lesson for next time

This kernel was already SIMD-wide and nearly allocation-free, yet it lost to a *representation* choice:
materializing two masks where one answer was needed. Halving the extractions paid about as much as
widening the vectors would have — and unlike [0009](0009-removing-checks-not-touches-does-not-pay.md),
the saving was real memory traffic (fewer stores into the tape buffer, fewer speculative loads past the
string end), which is what makes a difference in this pipeline.

Earlier versions of this entry pointed at a "larger remaining lever": caching stage 1's quote and
backslash positions so stage 2 stops rediscovering them. That lever was evaluated and rejected on
2026-12-21 — see [0010](0010-cached-quote-positions-from-stage-one.md): median string length in
these corpora (8-11 B) fits inside one vector width, and 67.6% of the bytes in the one long-string
corpus lie inside escaped strings that must be walked anyway, while the side buffer would add ~0.5
B of traffic per input byte.
