# 0010. Caching stage 1's quote positions for stage 2 does not pay

- Status: **not implemented** -- rejected by ceiling analysis before any plumbing was written
- Area: stage 1 → stage 2 interface, string scanning (`JsonStringScanner` → `BackslashAndQuote`)
- Host / JDK: Apple M2 Pro, OpenJDK 25.0.4.1 aarch64, NEON 128-bit species
  (`ByteVector.SPECIES_PREFERRED.length() == 16`)
- Provenance: corpus statistics and the microbenchmark below were run for this decision; no code change
  was attempted, so nothing here rests on a half-built implementation
- Supersedes the closing paragraph of [0008](0008-string-scanner-stop-character-test.md), which named this
  as the "larger remaining lever"

## The idea

Stage 1 already computes, per 64-byte block, exactly the masks stage 2 rediscover string by string:
`JsonStringScanner.next` derives `backslash = in.eq('\\')`, resolves `escaped` through `JsonEscapeScanner`,
and forms `quote = in.eq('"') & ~escaped` plus the `prefixXor` running `inString` state
(`JsonStringBlock(escaped, quote, inString)`). Those words are consumed to blank string interiors out of the
structural bitmasks and then discarded. `BackslashAndQuote.scan` afterwards re-finds quotes and backslashes
per chunk while copying. So: persist stage 1's masks, let stage 2 walk bit positions instead of testing each
chunk, and -- when a string contains no escapes at all -- replace the copy loop with one bulk
`MemorySegment.copy`, knowing where the terminator sits up front.

## What it would cost, and what it could save

Cost is memory traffic, paid unconditionally whether or not stage 2 benefits: two `long`s per 64-byte block
= 16 B written during stage 1 and read back during stage 2, i.e. **0.25 B stored + 0.25 B loaded per input
byte**. Stage 2 must still copy every string byte once regardless; the cache therefore adds up to ~50%
memory traffic over the bytes actually copied, and shrinks effective L1/L2 residency for the rest of the
pipeline.

What it saves is only the stop test, since the load/store work stays either way:

| string length | fused copy+test (ns/B) | copy only | bulk memcpy | stop-test share | memcpy gain |
|---|---|---|---|---|---|
| 8 | 0.080 | 0.078 | 0.184 | n/a | -132% |
| 11 | 0.057 | 0.056 | 0.294 | n/a | -420% |
| 16 | 0.166 | 0.147 | 0.211 | 11.2% | -27.4% |
| 24 | 0.120 | 0.107 | 0.148 | 11.3% | -22.5% |
| 59 | 0.080 | 0.066 | 0.093 | 16.7% | -16.0% |
| 128 | 0.072 | 0.054 | 0.048 | 25.2% | **+32.5%** |
| 505 | 0.062 | 0.054 | 0.033 | 13.3% | **+47.2%** |
| 2048 | 0.063 | 0.063 | 0.026 | 0.7% | **+59.6%** |

(ns per byte, minimum of seven trials, NEON 16-byte species. `n/a` marks the 8 B and 11 B rows: a string
shorter than one vector never enters the chunk loop in any variant, so there is no repeated test to save --
their residual gaps are measurement noise, not savings.)

So even granting a *free* position lookup, the entire removable cost is the comparison, movemask and branch
-- 11–25% of the copy loop, for strings long enough to loop more than once. Bulk memcpy only beats the
SIMD loop above about 128 bytes, by 32–60%.

## Why the corpora settle it

Measured string-length distributions (`c++/jsonexamples`, tokenizer pass over raw literals):

| corpus | strings | median | p95 | mean | max | bytes in escaped strings |
|---|---|---|---|---|---|---|
| twitter.json | 18,099 | **11 B** | 59 B | 20.4 B | 463 B | 12.5% |
| citm_catalog.json | 26,604 | **8 B** | 16 B | 8.3 B | 55 B | 0.0% |
| gsoc-2018.json | 34,128 | **8 B** | 505 B | 86.8 B | 2,770 B | **67.6%** |
| numbers.json | 0 | — | — | — | — | — |

Two facts kill the design, independently:

1. **Median string length is at or below one vector width.** Half of all strings never enter the chunk loop
   more than once, so the thing being cached saves nothing for them -- while the side buffer still costs
   0.5 B of traffic per input byte unconditionally. For key-dominated documents (`citm_catalog`: p95 = 16 B,
   zero escapes) the tax buys literally nothing: no escape-free short string can use bulk memcpy profitably
   (rows 8/11/16 above are negative), and the stop test is never repeated.
2. **Where strings genuinely are long, they are full of escapes.** On `gsoc-2018` -- the only corpus whose
   p95 (505 B) makes bulk copying attractive -- 67.6% of string bytes live inside escaped strings. Those must
   visit every backslash regardless of what the tape says about the terminator, so the SIMD walk continues
   chunk by chunk anyway. A cached end quote skips at most the last search, which for those lengths is one
   of many iterations.

The populations that could benefit and the populations that do benefit barely overlap.

## Decision

Not built. To be worth its ~0.5 B-per-input-byte tax, the payoff would need to be dominated by long
escape-free strings; measured corpora are dominated by strings shorter than one vector, with the long tail
consisting mostly of escaped content. Had the corpus skew been different, the next step would be to store
only the `quote` word (halving traffic) rather than both masks.

Recorded as a **measurement**, not a proof: it rests on three corpus medians, one escape share, and the
microbenchmark above. A workload whose strings routinely exceed a dozen vector widths and rarely escape
would move row 128+ into the black, and the conclusion with it.

## Lesson for next time

Before caching producer results across a stage boundary, measure the *length distribution* of the unit being
cached against the width of the vector doing the work. Here the median element fit inside a single iteration,
which means the saved test almost never runs, while the metadata tax applies to every byte of input.
Computing that statistic took minutes and no production code; implementing the cache would have meant a new
side buffer threaded through `JsonInput` plus correctness risk across UTF-8 validation, escape-state carry
across block boundaries, and tape offsets.

## Reproduce

The shape probe compares current kernel structure against the same loop minus the comparison and against
bulk platform copy, on off-heap segments pre-filled with no stop characters (forcing full-loop execution):

```java
static final VectorSpecies<Byte> SP = ByteVector.SPECIES_PREFERRED;   // 16 lanes on arm64

static void copyAndTest(long off, int len) {          // current shape
    for (int i = 0; i + SP.length() <= len; i += SP.length()) {
        ByteVector v = ByteVector.fromMemorySegment(SP, SRC, off + i, ByteOrder.nativeOrder());
        v.intoMemorySegment(DST, off + i, ByteOrder.nativeOrder());
        if (v.eq(VQ).or(v.eq(VB)).anyTrue()) return;
    }
}
static void copyOnly(long off, int len) { /* identical loads/stores, no comparison */ }
static void bulkCopy(long off, int len) { MemorySegment.copy(SRC, off, DST, off, len); }
```

Report the ratio `(copyAndTest - copyOnly) / copyAndTest` as the whole addressable saving, and compare it
with 0.5 B metadata traffic per input byte. String-shape statistics come from tokenizing raw literals in
`c++/jsonexamples` and reporting percentiles plus the share of bytes lying inside strings containing at
least one backslash. If the SIMD kernels are ever replaced, re-run this before trusting it on other hosts.

Related: [0008](0008-string-scanner-stop-character-test.md) recorded the mask fusion this idea would extend;
[0009](0009-removing-checks-not-touches-does-not-pay.md) is another case where work removed was work the
hardware never performed; [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md) is the same lesson about
materialized intermediates.
