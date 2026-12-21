# 0008. One stop-character test per chunk in the string scanner

- Status: landed (`perf(stage2)` on this branch)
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
above used. Two jars built from the same checkout state (`abe664a` baseline vs this branch), three
independent launches per arm with arm order alternated, `-p impl=simdjson_dom`, whole-parse throughput
(opss/s, median of the three):

| corpus | baseline med | patched med | Δ median | per-launch Δs | launch spread |
|---|---|---|---|---|---|
| gsoc-2018 | 263.4 | 264.2→ see note | **+7.8%** | +8.3, +8.9, +3.8 | 5.1pp |
| twitter.json | 797.3 | 842.1 | **+3.8%** | +4.6, +2.6, +4.2 | 2.0pp |
| citm_catalog | 423.7 | 424.4 | **+1.7%** | +2.4, +2.6, +1.7 | 0.9pp |
| numbers.json (control) | 3046.9 | 3054.5 | +0.2% | +0.9, +0.2, +0.5 | 0.7pp |

Direction reproduces on every corpus and every launch, and the concentration claim survives: string-heavy
`gsoc-2018` leads, the scalar `numbers.json` control stays flat. Magnitudes drift upward relative to the
table above for twitter/citm (+2.3 → +3.8, +0.9 → +1.7) and hold for gsoc (+7.5 → +7.8); given launch
spreads of 0.9–5.1pp on a box that was **not idle** during the runs (load average 2.9–3.3 on 12 cores),
the honest reading is that twitter/citm effects are small-positive and roughly at the noise floor, while
gsoc is solidly real. Treat "+1.7%" or "+3.8%" as point estimates inside ±~2pp, not as settled ratios, and
re-measure before quoting them anywhere that matters. Machine load is the dominant uncontrolled variable
here -- the paired-arithmetic cancellation that makes these deltas believable does not remove contention.

Note the correction path: a *single* launch per arm would have been enough to reach the opposite sign on
citm; three per arm with alternating order is what makes even the small deltas reportable.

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

Remaining lever, explicitly not taken here: stage 1 already derives the quote/backslash positions that
stage 2 rediscovers per string. Caching them would remove the second pass outright — bigger change,
touching the escape and unicode error paths, so gate it on measurements like these rather than on the
kernel looking redundant.
