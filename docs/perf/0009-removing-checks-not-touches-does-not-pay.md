# 0009. Removing bounds checks and instructions without removing touches pays nothing

- Status: **dead end** (negative result, deliberately not merged)
- Area: stage 1 structural-index writes (`BitIndexer`), and by extension any "shave the accessor" idea
  in stages 1–2
- Host: Apple M2 Pro, JDK 25.0.4.1, aarch64
- Suite / invocation: `JacksonMaterializeBenchmark -p impl=simdjson_dom`, `-f 2 -wi 6 -w 1s -i 8 -r 1s`;
  attribution via async-profiler (`-e cpu`, collapsed stacks, steady state)
- Provenance: measured during the investigation that produced
  [0008](0008-string-scanner-stop-character-test.md). The patch was a throwaway branch and was
  **rejected**, so these figures will not reproduce from `main` — they describe an experiment, not a
  shipped state. Sample counts and shares are reproducible with the command above.

## Hypothesis

FFM access checking looked enormous in the profile. On the DOM pipeline arm,
`AbstractMemorySegmentImpl.checkBounds` + `MemorySessionImpl.checkValidStateRaw` accounted for roughly
**44%** of sampled CPU, with the largest single call site being `BitIndexer.writeIndex`: every
structural index discovered in stage 1 was written with its own
`segment.set(ValueLayout.JAVA_INT, off, v)`, each carrying a bounds check and a session-state load that
C2 could not fold away across data-dependent offsets.

Prediction from an instruction-count model: replacing N guarded stores per 64-byte block with one
guarded bulk transfer should recover most of that 14%-of-CPU share, i.e. several percent end to end.

## Experiment

Stage the indexes into a reusable `int[]` inside `BitIndexer` and flush the block with a single
`MemorySegment.copy(int[], …)` — identical values, identical ordering, one bounds/session check per
block instead of one per index. Strictly less work; semantics untouched (including the deliberate
past-`cnt` over-write that the C++ stepped write chain performs and that the `[n] = len` sentinels
later overwrite).

## Result: null

The checks really did disappear from the profile — guard share fell from ~44.1% to ~34.4% of samples —
and **end-to-end throughput stayed inside fork noise** (single-digit-percent differences appearing in
both directions across repeats; the harness reports raw ops/s, so treat this as a negative result
rather than a masked win). Rejected, not merged.

Why the instruction-count model failed here: those guard frames sit on *dependent* memory operations
that overlap with the streaming stores the loop must perform anyway. The core is waiting on cache lines
(input buffer, structural-index array, tape), not on predicates, so deleting the checks deleted work the
machine had already hidden. Contrast with [0008](0008-string-scanner-stop-character-test.md), which
paid off precisely because it removed **touches** — fewer stores into the tape buffer and fewer
speculative loads past the end of short strings.

## Rules this implies

- Do not "optimize" stages 1–2 by trimming instructions, bounds checks, branches or accessor overhead
  while leaving the number of memory touches unchanged. Expect null.
- The productive axes are: fewer passes over the same bytes, fewer bytes written/read, better locality
  (which is also why the allocation wins in [0002](0002-simd8-wrapper-allocation-tax.md) and
  [0005](0005-tapetype-fromtag-cloned-values.md) came with *bytes removed*, not merely objects removed).
- Beware profile shares when planning work: a frame occupying 44% of *samples* is not 44% of *time you
  can reclaim*. Sampling attributes cycles to whichever instruction is resident while the core stalls.
  Confirm a hypothesis by measuring the change, as this dead end did.
- Related caution about folklore measurements:
  [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md) and
  [0004](0004-flat-goto-stage2-walk-is-slower.md).
