# 0002. A per-operation vector wrapper dominated stage 1 allocation

- Status: landed (the static-helper rewrite shipped; see `Simd8`'s class javadoc)
- Area: stage 1 / Vector API shim layer
- Provenance: figures recorded in [`src/jmh/BENCHMARKS.md`](../../src/jmh/BENCHMARKS.md) ("Allocation
  diagnostics") alongside the shipped diagnostic; **re-measured 2026-12-08 against paired worktrees at `30eb622^` and `30eb622`**;
  the kernel figures reproduced within ~8% (see "Re-measured" below), so they are no longer
  treated as folklore-only

## Finding

`Simd8` began as an immutable instance wrapper around one `ByteVector`, mirroring C++
`simd8<uint8_t>`. Every SIMD operation returned a new wrapper, so the stage-1 classification chain
allocated **one object per SIMD operation**: stage 1 allocated roughly 20-28x the input size.

Escape analysis did **not** rescue it — the wrapper was not scalarized on the hot path. Raw
`ByteVector` values, by contrast, are pure locals that the JIT keeps in registers and allocate
nothing.

Measured with the shipped diagnostic on a stage-1 classification chain (historical record):

| kernel | ns/block | B/block |
|---|---|---|
| `Simd8` instance wrapper | ~49 | ~486 |
| raw `ByteVector` equivalent | ~10.6 (**4.7x** faster) | 0 |

Both produce bit-identical masks, so the difference was pure representational overhead.

## Resolution

`Simd8` exposes the same operations as **static** helpers taking and returning `ByteVector` directly,
so the stage-1 kernel stays in locals/registers with zero per-operation allocation. See the
"why static, not an instance wrapper?" paragraph in
[`Simd8`](../../src/main/java/org/simdjson/vector/Simd8.java).

## Re-measured (paired trees around `30eb622`, Apple M2 Pro, JDK 25.0.4.1)

The claim turned out to be checkable after all, in two independent ways. Method: detached worktrees at
`30eb622^` (boxed `Simd8`, one `private final ByteVector value`) and `30eb622` (static helpers), the
shipped `AllocationDiagnostics` run identically in both, plus a whole-document `Stage1Benchmark`
comparison under `-prof gc` with arm order alternated.

Kernel level, the historical claim **reproduces** -- and this time across independent processes rather
than rounds. The boxed era left a usable instrument behind: the revision at `30eb622^` ships a diagnostic
holding **both arms in one binary**, `Simd8 wrapper` alongside `de-allocated`, so the comparison is immune
to cross-build drift. Five separate JVM launches, `twitter.json`, 2,000 passes each:

| arm | median ns/block | launch range | spread | bytes/block |
|---|---|---|---|---|
| `Simd8` wrapper (boxed) | **49.67** | 48.22-53.71 | 11% | **483.0** every launch |
| de-allocated (static chain) | **10.38** | 10.20-11.67 | 14% | **0.0** every launch |

Ratio of medians **4.79x**; per-launch ratios 4.26 / 4.27 / 4.73 / 4.81 / 5.20, median **4.73x**. Masks were
bit-identical (`0 / 9,867`) in all five runs, so the difference remains pure representational overhead.

That confirms the original source-comment claim almost exactly -- it said "~49 ns, ~486 B, 4.7x"; measured
medians are 49.67 ns, 483.0 B and 4.73x. It also **corrects the number this entry carried until today**:
an earlier revision of this section reported 52.63 against 10.25, i.e. **5.13x**, taken from a single launch
that happened to sit at the top of the distribution now visible (the fastest observed wrapper reading was
53.71 ns and the slowest de-allocated 11.67 ns). The instruction this lesson teaches cuts both ways, and it
took measuring my own figure to prove it: never promote one launch's arithmetic into a headline ratio.

Per-operation allocation, boxed side: `Simd8.or + anyBitSet` 32 B, `or + and + anyBitSet` 64 B,
`prev + anyBitSet` 32 B, `lookup16 + anyBitSet` 32 B -- every one **0.0 B** on the static side, where
raw `ByteVector` measures 0.0 B as well. On the shipped tree the helpers also cost nothing relative to
hand-written raw code, now measured across five independent JVM launches of the shipped
`AllocationDiagnostics`: raw median 10.62 ns/block against
helpers 10.06, ratio 0.94x, masks bit-identical in every one of the five runs. That supersedes the single
earlier pair (10.02 against 11.94, i.e. 0.84x) whose margin did not survive relaunching. Helpers are never
slower than raw, but the apparent edge sits inside launch-to-launch noise, so what is claimed here is
parity plus zero allocation -- not a speedup.

A correction to how this section described itself earlier today. It claimed the shipped binary held only
static arms and therefore "relaunching cannot corroborate the boxed column -- attested once". That was
wrong in the convenient direction: the boxed arm needs no reconstruction, because `30eb622^` is one commit
back and *its* diagnostic already holds both arms. Reaching for "unverifiable" spared the effort of checking
whether the instrument survived, which is precisely the failure this directory exists to prevent. What was
true in that passage -- that the helper-vs-raw comparison on the current tree says nothing about boxing --
is now stated where it belongs, above, alongside data that does test it.

Whole-document stage 1 tells a narrower story than the kernel number suggests, and mixing the two scopes
would overstate the result:

| stage-1, twitter.json (631,515 B = 9,867 blocks) | boxed | static |
|---|---|---|
| throughput | 579-602 ops/s | 713-789 ops/s |
| allocation | 16.29 MB/op (**~25.8x** input size) | 6.8-8.1 MB/op (**~11-13x**) |

So the historical "~20-28x the input size" figure matches the **boxed** pipeline measured today almost
exactly, and the refactor removed about half of whole-stage-1 allocation while the kernel-level tax went
to zero. It did not make stage 1 allocation-free: what remains is Vector API mask and shuffle scratch
that has nothing to do with wrapper objects -- see [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md),
which found ~90% of surviving stage-1 bytes are `byte[]` materialized inside the Vector API's own
templates. Quoting the kernel's ~4.7x as a stage-1 speedup would confuse scope with magnitude: whole
stage 1 gained roughly 1.2-1.3x, because the classification chain is a minority of its time.

Limits: single host and JDK, one fork per arm, two alternating rounds per configuration -- repetitions
*within* a launch rather than independent JVM launches, which is why the allocation columns are quoted
precisely (spread ~19% on the static side against near-deterministic 16.29 MB/op boxed) while every
nanosecond ratio here is directional. Absolute throughput does not transfer across lane widths or JIT
versions. No source changed.

## Lesson for next time

On this stack, a value-type-looking wrapper over the Vector API is not free even when the object is
obviously short-lived: do not introduce per-operation allocations to express SIMD state, and check
allocation (via `-prof gc` or the diagnostic below) before concluding a kernel is compute-bound.

## Reproduce the diagnostic

```bash
java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
     -cp build/libs/simdjson-jvm-*-*-jmh.jar \
     org.simdjson.benchmark.diagnostic.AllocationDiagnostics twitter.json 1000
```

Prints allocation per operation (raw `ByteVector` = 0 B/op) and compares the two stage-1
classification chains. Related: [0005](0005-tapetype-fromtag-cloned-values.md) is the same failure
mode — hidden per-element allocation — found in the DOM read path instead of stage 1.
