# 0011. Handing out a view per node dominated DOM traversal cost

- Status: in review (`feat/dom-cursor`, PR #7); both arms run from the PR head with the command below
- Area: DOM navigation / public read API representation
- Host / JDK / invocation: Apple M2 Pro, JDK 25.0.4.1, `DomTraversalBenchmark -f 2 -wi 5 -w 1s -i 8 -r 1s -prof gc`
- Provenance: measured on this branch against its parent (`main` at `8dde44e`), which already carries the
  deferred-key work from [0007](0007-eager-key-decoding-in-dom-iteration.md). The branch has since been rebased
  onto `main` at `73d1f27`, which changes documentation only, so these figures still stand against the new base
  without a re-run. Both arms ship in the same jar,
  so JIT, allocator and heap are fixed and the arms differ only in traversal idiom. This closes the question
  0007 left open: "what remains of the walk tax is the per-element `TapeRef`/`DomElement` view handoff".

## Question

`JacksonParseBenchmark`'s DOM arm trailed `jackson_tree` on deeply nested documents even after key decoding
went lazy. Comparing it against `JacksonMaterializeBenchmark` put traversal at 3-16% of *whole-operation*
throughput, but that divisor is almost entirely parsing and understates what a walk costs on its own — the
axis-splitting lesson of [0001](0001-jackson-baseline-and-axis-decomposition.md). `DomTraversalBenchmark`
therefore parses once per trial and times only the walk. Both arms count identical leaves in identical
order and `setup()` aborts the trial if they disagree, so a fast-but-wrong traversal cannot win.

## Mechanism

`DomElement`/`DomArray`/`DomObject` produce a fresh wrapper per visited node. Each is constructed inside
`Iterator.next()` and returned to the caller, so it escapes by construction and escape analysis cannot
remove it — the same boundary condition as [0002](0002-simd8-wrapper-allocation-tax.md). A sweep therefore
costs one to three short-lived objects per element, surfacing as young-generation work rather than as wrong
results. `DomCursor` keeps one mutable position stepped over raw tape slots; its residual footprint is a
constant ~640 B/op regardless of document size, which is the ancestor stack allocated on first descent (two
`long[32]`, a `boolean[32]`, plus headers) and reused across `reset()` calls and across documents.

## Measured

| document | views -> cursor (ops/s) | verdict | B/op views -> cursor | collections over the arm's run |
|---|---|---|---|---|
| citm_catalog.json | 2,199 -> **5,675** | **+2.6x**, clear of error bars (±170 / ±83) | 1,097,867 -> 593 (**-99.95%**) | 111 -> ~0 |
| twitter.json | 7,214 -> 7,425 | **indistinguishable from parity** (+2.9%, ±485 / ±487) | 590,121 -> 641 | 149 -> ~0 |
| numbers.json | 16,432 -> 13,364 | **-19%, real** (±270 / ±396) | 400,056 -> 641 | 189 -> ~0 |

The verdict column is the finding, not the percentages: **one document class wins decisively, one is a tie,
one regresses.** Garbage is eliminated everywhere — 600-1800x less, independent of shape. Allocation figures
carry sub-0.05% error and are effectively exact; the throughput claims are the ones needing error discipline,
which is why twitter is reported as a tie rather than as "+2.9%". On citm the view arm allocates ~1.1 MB to
walk a 1.7 MB document: roughly two thirds of a byte of short-lived wrappers per byte of input.

Why the split falls where it does: deep object graphs spend much of the walk constructing
`KeyValuePair`/`DomObject`/iterator triples, so removing them removes work. A wide flat scalar array has
barely a wrapper per element to remove, while stepping still carries a branch per element that a tight
`DomArray` foreach does not — so the cursor loses there. Consistent with
[0009](0009-removing-checks-not-touches-does-not-pay.md): what pays is removed touches and bytes, not removed
ceremony, and where the object was nearly free the win correctly fails to appear.

## Guidance that follows

`DomCursor` complements the view API; it does not replace it. Use it for long-lived or repeated traversals and
for serving paths where young-GC work shows up in tail latency — that benefit is shape-independent, since the
garbage goes away everywhere. For a one-off sweep of a flat array keep plain `DomElement` iteration; the cursor
is measurably worse there. Both stay supported and `DomCursor`'s javadoc carries the same tradeoff, so the
choice should not depend on having read this file.

## Guardrail

The failure mode here is silent: a later edit could reintroduce a per-node allocation while every behavioural
test still passes, because none of them look at garbage. `DomCursorTest` pins an absolute budget on the
structural path — under 1 byte per visited element over 5,000 sweeps after warmup, from a steady state
retaining nothing (a stray reference is 16-32 B) — asserted alongside node-for-node equivalence with the view
walk, so the property cannot be bought by changing behaviour.

## Limits of these figures

Single host (Apple M2 Pro, NEON), one launch pair per document; repeat-launch variance was not captured. Treat
the *sign* of each verdict as load-bearing and the ratios as directional. Not verified on AVX2/AVX-512, which
matters given the platform-dependent history in [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md) and
[0004](0004-flat-goto-stage2-walk-is-slower.md). Reproduce with:

```bash
java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -jar build/libs/simdjson-jvm-jmh.jar DomTraversalBenchmark -f 2 -wi 5 -i 8 -prof gc
```

Related: [0005](0005-tapetype-fromtag-cloned-values.md), [0006](0006-zmij-digit-core-no-allocation-per-number.md),
[0007](0007-eager-key-decoding-in-dom-iteration.md).
