# 0003. Scalar UTF-8 validation beats the vectorised lookup4 kernel on arm64

- Status: **measured** (2026-12-08) -- the direction the old comment asserted was right; its size was
  about half the truth, and its stated cause was wrong
- Area: stage 1 / UTF-8 validation
- Host / JDK: Apple M2 Pro, OpenJDK 25.0.4.1 Homebrew, arm64 Darwin, NEON 128-bit preferred species
  (`ByteVector.SPECIES_PREFERRED.length() == 16`)
- Outcome: the scalar form wins on this host and keeps its place. `Utf8Lookup4` is left untouched
  here -- this entry records the measurement only; its removal is a separate change because it
  first needs the differential test re-anchored (see Disposition)

## Claim as originally recorded in the source

`JsonStructuralIndexer` selected a **scalar** UTF-8 validator over the SIMD `Utf8Lookup4` kernel for
the non-ASCII branch, on the grounds that:

- the SIMD version was slower on arm64/NEON, because its `rearrange`-based byte shifts and the
  materialising `lanewise` operations dominate the block;
- a branchy scalar scan over a bulk-copied block measured about **35% faster** for stage 1 on
  non-ASCII corpora (twitter), and never slower on ASCII ones.

A related note in `Utf8Lookup4` claimed about **2x stage-1 tax** on string-heavy inputs "because the
JIT cannot keep the intermediate values in registers". None of it was reproducible: no commit,
benchmark output or profile backed these figures. An interim revision of this file then presented
tables as though a measurement had been made when none had; that fabrication was retracted before this
real run existed. This file is introduced by a single pull request whose commit list carries both
steps -- the retraction, then the replacement -- rather than quietly presenting the entry as though it
had always been accurate. Pointing at the review rather than `git log` is deliberate: this repository
squash-merges, so the intermediate commits survive only here.

## Measured -- steady state

Both validators were fed identical buffers 64 bytes at a time (`BLOCK = Simd8x64.BLOCK_SIZE`) over five
corpus files truncated to 4 MiB plus three synthetic streams built to isolate the interesting mix. The
scalar side reproduces the production wiring exactly, staging copy included
(`MemorySegment.copy` into one reused 64-byte array, then 64 x `ScalarUtf8.next(int & 0xff)`); the SIMD
side uses `Simd8x64.loadInto` + `checkNextInput`, with `isAscii()`-flagged delivery through
`checkNextAscii` measured separately. Agreement between the two was required *before* any timing was
taken, over every stream.

Warmup is **adaptive, not fixed**, and this mattered more than expected. A fixed iteration count produced
ratios that were meaningless: the same cell measured 162 and 62 ns/block depending purely on when it ran,
because tiered compilation reshapes this kernel late. Each cell therefore runs until the trailing window
of 12 passes spans under 5% peak-to-peak and stops trending down; every cell reached a genuine plateau,
and the two rounds (ordering alternated) agree to within ~1%, which is what makes the ratios quotable at
all. Any future harness comparison without this property will produce numbers as junk as the ones it
replaces.

ns per 64-byte block at plateau, scalar -> SIMD:

| stream | blocks | scalar | `checkNextInput` | ratio | SIMD B/block |
|---|---|---|---|---|---|
| gsoc-2018.json | 51,997 | 49.7 | 110.5 | **2.2x** | 320 |
| citm_catalog.json | 26,987 | 49.1 | 108.0 | **2.2x** | 325 |
| canada.json | 35,172 | 48.8 | 107.6 | **2.2x** | 320 |
| apache_builds.json | 1,988 | 48.5 | 83.5 | 1.7x | 320 |
| twitter.json | 9,867 | 55.2 | 62.0 | 1.1x | 687 |
| synth-mostly-ascii | 16,384 | 49.1 | 153.4 | **3.1x** | 1,904 |
| synth-cjk-3byte-dense | 16,384 | 62.4 | 153.6 | **2.5x** | 1,904 |
| synth-emoji-4byte | 16,384 | 53.6 | 155.1 | **2.9x** | 1,904 |

Delivering through the ASCII-flag entry point (`checkNextAscii(isAscii(), ...)`) is **not** reliably
better than plain `checkNextInput`: it wins on gsoc (89.3 vs 110.5 ns) and loses elsewhere (apache 95.7,
synth-emoji 168.3). There is no reason to prefer the pre-classified entry point, and the SIMD route loses
either way.

So the comment's **direction is confirmed** while its **magnitude was roughly half the truth**: it claimed
~35% ("scalar ~1.4x faster"), where the plateau measurement puts the SIMD kernel **1.7x-3.1x** behind on
non-ASCII work. Its sibling remark ("~2x stage-1 tax on string-heavy inputs") was closer to the truth than
the headline figure. Both are Apple-M2-Pro-specific; nothing here transfers to AVX-capable hosts, where the
C++ lineages these kernels descend from behave differently -- read this as a data point about this host,
not a general verdict on SIMD UTF-8 validation.

## Mechanism -- allocation, not shift cost

The asserted cause was computational: `rearrange`-based byte shifts and materialising `lanewise` ops. That
is not where the machine is spending its time. JFR `ObjectAllocationSample` over a dense multi-byte loop
attributes **12.7 GB sampled, ~100% of it `jdk.incubator.vector.Byte128Vector`**, created inside the
validator's hot path:

| share | allocated in | reached via |
|---|---|---|
| 21.5% | `blendTemplate` | `prev` <- `checkUtf8Bytes` |
| 18.0% | `lanewiseTemplate` | `saturatingSub` <- `checkUtf8Bytes` |
| 17.9% | `lanewiseTemplate` | `or` <- `checkUtf8Bytes` |
| 16.1% | `lanewiseTemplate` | `xor` <- `checkUtf8Bytes` |
| 12.4% | `lanewiseTemplate` | `reduceOr` <- `isAscii` |
| 10.0% | `lanewiseTemplate` | `and` <- `checkUtf8Bytes` |

That matches the throughput table: roughly **320 B/block on corpus input and ~1.9 KB/block on synthetic
dense multi-byte**, against a flat **224 B/pass for the scalar validator**, which allocates essentially
nothing because it reuses one staging array. The mechanism is therefore already documented in
[0002](0002-simd8-wrapper-allocation-tax.md): each operation hands back a fresh escaping vector object,
escape analysis does not collapse them, and the churn -- not nibble shuffles -- is what costs. Two
corollaries follow, neither stated in the original comment:

- reviving the SIMD path requires making the lane-wise chain operate on reusable, register-resident
  vectors first. De-allocation is a **precondition** for any such experiment, not something to optimise
  afterwards;
- the remedy is the pattern [0002](0002-simd8-wrapper-allocation-tax.md) established for stage 1: static
  helpers over local `ByteVector` values the JIT keeps in registers. Same defect class, different
  subsystem.

Not answered here, deliberately: how much of the 1.7x-3.1x gap is allocation versus intrinsic chain cost.
Separating them needs a de-allocated variant of the kernel, which does not exist, so no percentage split
is claimed.

## Disposition -- unused, but removable only with its test re-anchored

`Utf8Lookup4` has no production callers. Stage 1 validates non-ASCII blocks with `ScalarUtf8`, and
`Simdjson.validateUtf8` routes through `Utf8Validator`, which turned out to be a hybrid doing the same
thing: it skips pure-ASCII blocks with a SIMD reduction and defers non-ASCII ones to `ScalarUtf8`, so it
never called the lookup4 kernel either. Deleting it therefore removes dead code without touching shipped
behaviour.

One catch keeps this from being a pure delete: the class is the reference implementation behind
`ScalarUtf8DifferentialTest` (~70k assertions comparing the live scanner against it). Remove the kernel
without replacing that role and the suite silently degrades into self-agreement. The replacement should
be `java.nio.charset`'s strict decoder -- a stronger fixture, not merely a convenient one, because
`java.nio` is independently implemented and Unicode-conformance-tested by the JDK maintainers, so
agreement says something about bytes real parsers see rather than about two scanners written here
failing alike; with `CodingErrorAction.REPORT` on malformed input, truncated tails, lone continuations,
overlong forms and encoded surrogates all decode-fail, matching what stage 1 requires. That swap plus the
deletion arrive as their own change, since they alter test scaffolding and production sources rather than
documentation.

Until then the entry stands as the reason nobody should re-introduce a SIMD validator here without
first satisfying the precondition above: this chain must stop allocating per operation before it can
compete.

Related: [0001](0001-jackson-baseline-and-axis-decomposition.md)'s rules (same host, named suite, plus
allocation) are what made the difference visible; [0004](0004-flat-goto-stage2-walk-is-slower.md) is
another arm64-specific result that held only until someone measured it properly.
