# 0004. A flat goto-style stage-2 walk lost to recursion

- Status: dead end (measured once; recorded from an in-code comment, no benchmark output retained)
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

## Why this deserves a file

It reads like an obvious win — less call overhead, more cache-friendly linear walk — so it invites
repeat attempts, and the Java-specific reason it fails (the megamorphic indirect branch per token
defeating the predictor, versus a call stack that already carries the continuation for free) is not
visible without running it.

Status caveat: like [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md), the measurement predates
this directory — no host, JDK, JMH invocation or delta was preserved, only the direction of the
result. Treat it as strong prior knowledge, not as a number.

If revisited, measure with the shipped suites and state host/JDK, e.g.:

```bash
./gradlew jmh -Pjmh.include='JacksonMaterialize' -Pjmh.profilers=gc
```
