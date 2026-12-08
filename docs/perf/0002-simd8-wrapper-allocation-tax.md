# 0002. A per-operation vector wrapper dominated stage 1 allocation

- Status: landed (the static-helper rewrite shipped; see `Simd8`'s class javadoc)
- Area: stage 1 / Vector API shim layer
- Provenance: figures recorded in [`src/jmh/BENCHMARKS.md`](../../src/jmh/BENCHMARKS.md) ("Allocation
  diagnostics") alongside the shipped diagnostic; **not re-measured when this file was written**, so
  treat the exact ns/block as historical. The direction of the result is corroborated by why
  `Simd8` looks the way it does today.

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
