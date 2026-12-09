# 0004. A flat goto-style stage-2 walk lost to recursion

- Status: dead end, **now re-measured** (2026-12-08): direction confirmed, magnitude quantified --
  the flat walk loses ~13-25% on most documents and reaches rough parity on one
- Area: stage 2 / structural-index walk
- Provenance: transcribed from the design note in
  [`DomParserImpl`](../../src/main/java/org/simdjson/vector/DomParserImpl.java) (~L70-77). Direction
  of the result trusted, magnitude unrecorded — re-measure before spending effort here again.

## Idea that was tried

Upstream C++ models the stage-2 walk as containers pushing/popping scope, and a flat variant exists
there too: one loop over structural indexes with a `switch (state)` dispatching on the open
containers, driven by an `is_array` buffer (one bool per nesting depth recording whether the open
container at that depth is an array) instead of the call stack. The port already avoids `is_array`
because its recursive walk (`objectBegin`/`arrayBegin` each owning their continuation loop) encodes
the continuation in the call stack.

## Result

The flat, goto-based walk was implemented and benchmarked: **consistently slower**. The per-token
`switch (state)` indirect dispatch costs more than the recursion it replaces. Consequently
`is_array` was removed as dead state rather than kept for a future flat walk, with the explicit
warning in the source: *do not re-add `is_array` unless the walk becomes flat.*

## Re-measured (`be1974c`, one binary, two JVMs)

Method: the flat walk is selected by `-Dsimdjson.stage2.walk=flat` against a `private static final`
gate read at class init, so the arms cannot share a process. One binary, two JVM invocations per
corpus, therefore -- same classes, same JIT version, only the branch differs. Stage 1 runs identically
for both, so every difference below belongs to the walk. Timing loop warms up until the trailing
median settles (<2% movement), because a fixed iteration count would compare different JIT generations
and credit compiler progress to the algorithm. Four rounds with the arm order alternated. Apple M2 Pro,
JDK 25.0.4.1, stage-2 ns/pass (median over rounds):

| document | recursive | flat | flat penalty |
|---|---|---|---|
| twitter.json | 571,156 | 663,938 | **+16.2%** |
| citm_catalog.json | 1,173,552 | 1,427,333 | **+21.6%** |
| gsoc-2018.json | 1,815,240 | 1,714,042 | -5.6% (parity) |
| deep32 | 2,110,271 | 2,599,740 | **+23.2%** |
| deep96 | 6,800,812 | 7,859,584 | **+15.6%** |
| deep300 | 20,569,824 | 23,330,656 | **+13.4%** |
| wide-shallow | 1,765,730 | 2,198,208 | **+24.5%** |

`numbers.json` is omitted deliberately: at that size the measurement's own round-to-round spread
(~138%) exceeds any effect, so reporting its number would be noise wearing a percentage sign.

Direction holds and is not marginal: recursive is faster on 7 of 8 documents and flat is slower in 28
of 32 paired observations, with a median penalty of ~19%. Two findings refine the original note:

- **Identical output.** The tape digest matched between arms for every document, so this compares two
  ways of producing the *same* tape rather than two parsers of differing correctness -- which is the
  check that makes the ratio meaningful.
- **Depth is not the axis.** Nesting 32 vs 300 levels moves the penalty from +23% to +13%, i.e. it does
  not grow with stack depth as the "recursion pays for frames" story would predict. The penalty looks
  broad and shape-driven (dispatch plus bookkeeping per token) rather than proportional to nesting. On
  `gsoc-2018` the flat walk is even marginally ahead (-5.6%), inside its own ~9% spread: honest reading
  is parity there, not a win.

Harness source lives under `build/walk-ab/` (scratch, not committed); reproduce needs the
`simdjson.stage2.walk` property present, i.e. a revision at or after `be1974c`.

## Why this deserves a file

It reads like an obvious win — less call overhead, more cache-friendly linear walk — so it invites
repeat attempts, and the Java-specific reason it fails (the megamorphic indirect branch per token
defeating the predictor, versus a call stack that already carries the continuation for free) is not
visible without running it.

Status caveat: like [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md), the measurement predates
this directory — no host, JDK, JMH invocation or delta was preserved, only the direction of the
result. Treat it as strong prior knowledge, not as a number.

Revisiting means beating a per-token dispatch cost of ~13-25%, not re-litigating whether the flat form
is "cleaner". Any future attempt should reuse the digest gate above: if the two walks do not emit the
same tape, a timing difference is a bug report.
