# 0007. Object iteration decoded every key eagerly, so a lazy DOM allocated more than Jackson

- Status: landed (`perf(dom): decode object keys on demand instead of per iteration step`, PR #6)
- Commit: `5724558`
- Area: DOM navigation / public read API representation
- Host / JDK / invocation: Apple M2 Pro, JDK 25.0.4.1, shipped suites with `-f 2 -wi 5 -i 8`;
  attribution via async-profiler on the `JacksonParseBenchmark` walk arm
- Provenance: figures transcribed from the commit body, which reproduced the profiler attribution and
  the JMH invocation; pre/post revisions are reachable in history for a direct re-run

## Symptom

`JacksonParseBenchmark`'s DOM arm allocated far more per parse than Jackson's *eager* tree build:
2,100 kB against 1,560 kB per `twitter.json` parse. For a lazily materialised DOM — the design's whole
premise, cf. [0005](0005-tapetype-fromtag-cloned-values.md) — spending *more* than an eagerly built graph
during read access inverts the claim the representation makes. async-profiler put `TapeRef.getString` at
**22.0% of CPU**, with `byte[]`/`String` among the hottest allocation sites.

The cause sat in the iteration API rather than in the tape: `DomObject`'s iterator escaped every member
name into a `String` — a byte copy out of the parser's string buffer plus a UTF-8 decode — on every
step, whether or not the caller ever looked at the key. Iterating *values* therefore still paid full key
decoding, and while that decode allocated through the pair, `KeyValuePair` could not be scalar replaced.

## Fix

Pairs carry the key's tape slot and materialise the `String` on the first `key()` call, caching it
afterwards, so a values-only walk decodes no names at all. `keyLength()` and `keyEqualsBytes(byte[])`
expose the zero-copy key comparison C++ gets from `std::string_view` members, so filtering walks stay
allocation-free too. `KeyValuePair` moves from record to final class with an identical accessor surface,
the same public constructor and record-compatible `equals`/`hashCode`/`toString`; `ObjectIterator` also
drops a temporary `TapeRef` per step (the value's reference doubles as the cursor advance).

## Measured (`simdjson_dom` arm of the walk suite, eager -> lazy)

| corpus | throughput | allocation |
|---|---|---|
| twitter.json | 550 -> **730 ops/s** (+32.8%) | 2,100 -> **446 kB/op** (-79%) |
| citm_catalog | 262 -> **348 ops/s** (+32.9%) | 4,324 -> **489 kB/op** (-89%) |
| gsoc-2018 | 209 -> **253 ops/s** (+21.4%) | 2,256 -> **304 kB/op** (-87%) |
| numbers.json (control) | 2,588 -> 2,545 ops/s (noise) | 401 -> 401 kB/op (**bit-identical**) |

`numbers.json` walks arrays only, so it never touches a key name: unchanged throughput and identical
allocation there isolate the gain to key decoding rather than host drift. Against the same parse consumed
with no traversal, the walk tax falls 29.5%/36.2%/20.0% -> 6.4%/15.3%/2.8%; versus `jackson_tree` the arm
moves 0.55 -> 0.73 (twitter), 0.65 -> 0.86 (citm), 0.56 -> 0.68 (gsoc) — and navigation allocates less
than Jackson's tree build again (0.45 MB against 1.56 MB), restoring the premise that
[0005](0005-tapetype-fromtag-cloned-values.md) had chipped at.

Re-profiling the walk arm confirms the mechanism rather than just the aggregate: `TapeRef.getString` gone
(22.0% -> **0.0%** of CPU), `DomObject` iteration down from 24.0% to 3.8%, and `KeyValuePair` vanished
from the allocation profile entirely — once the decode stopped blocking escape analysis, the pair itself
is scalar-replaced. Absence from an allocation profile is therefore evidence about the *surrounding* code,
not only about the named type.

## Correctness pin

`KeyValuePairTest` fixes order, unescaping (including multi-byte keys), deferred decode, detached-pair
behaviour and the record-compatibility surface, plus a **self-calibrating allocation gate**: a
values-only walk must stay below 0.75x the bytes-per-field of a key-touching walk, with an absolute floor
so the assertion cannot pass by both sides measuring nothing. Under eager decoding the two costs are
identical (ratio ~1.0), so reintroducing the old behaviour fails the build. Gating on a ratio between two
paths rather than on a frozen byte count asserts the property, survives unrelated allocation changes, and
cannot be satisfied by a limit someone bumps when it starts failing for the wrong reason.

## Lesson for next time

A lazy representation is only as lazy as its convenience API. The tape was doing the right thing;
iterating *values* decoded *names* because the pair type materialised the key structurally, on a path
invisible to callers who never touched `key()` and unreachable from outside. When an API hands back
something a caller may ignore, defer constructing it and expose the zero-copy alternative
(`keyEqualsBytes`, `keyLength`) beside the allocating accessor, so the fast path stays fast without
reaching for internals.

What remains of the walk tax is the per-element `TapeRef`/`DomElement` view handoff — a separate question
from this one, and the reason the arm still trails `jackson_tree` on twitter despite allocating about a
third as much. Related: [0005](0005-tapetype-fromtag-cloned-values.md) (same subsystem, hidden per-element
work found the same way), [0006](0006-zmij-digit-core-no-allocation-per-number.md).

## Independently confirmed on today's tree (2026-12-08, Apple M2 Pro, JDK 25.0.4.1)

The original figures came from the change's own before/after commits, which cannot be re-run without
reconstructing the eagerly-decoding iterator. What can be measured directly on the shipped tree is the
thing eager decoding used to cost every member: forcing `KeyValuePair#key()` versus never calling it.
Both arms walk the same parsed document with identical traversal order, cursor work and wrapper
construction, and fresh pairs arrive from the iterator each pass -- which matters, because the deferred
key is cached per pair, so reusing pairs would time a cache hit and quietly understate the cost. The
difference between arms therefore attributes to key materialization alone. Median over 41 samples after
an unconditional 400-pass warm-up (an early-exit stability test timed arms at different JIT tiers and
produced impossible spreads on structurally similar walks):

| corpus | object members | key decode ns/member | key Strings B/member | walk-time inflation |
|---|---|---|---|---|
| twitter.json | 13,345 | +24.89 | +88.6 | +182% |
| citm_catalog.json | 25,869 | +15.82 | +75.2 | +27% |
| gsoc-2018.json | 18,960 | +36.74 | +77.3 | +378% |

The mechanism holds up: eagerly materializing names costs roughly **75-90 bytes and 16-37 ns per
member**, in exchange for nothing a values-only walk needs. Decode time scales with key length (gsoc's
long keys triple citm's cheap ones), while the allocation cost is near-constant per name -- two
identical objects (`String` plus its backing copy) regardless of content. The walk-time inflation column
varies wildly (+27% to +378%) precisely because it divides by a baseline that differs per document:
citm's walk is dominated by other work, so identical absolute per-member cost shows up diluted there and
enormous on gsoc. Read the absolute per-member columns, not the percentage.

This corroborates the direction of the historical result rather than reproducing its arithmetic: those
figures were A/B across reconstructed pipeline states including wrapper-elimination effects, whereas
this measures one isolated mechanism on the shipped tree. Both point the same way -- a walk that never
touches names should not pay for them -- and the ~75-90 B/member explains how navigation went from
allocating more per parse than Jackson's whole tree build to less.

Scope limit worth stating: forcing `key()` here measures materialization *cost*, not the API decision.
A caller that legitimately needs every name still pays this either way; deferring merely stops charging
callers who never ask. Scratch harness lives under `build/keyab/` and is not committed.
