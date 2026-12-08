# 0003. Scalar UTF-8 validation beats the vectorised lookup4 kernel on arm64

- Status: landed -- design choice confirmed by direct measurement (2026-12-08)
- Area: stage 1 / UTF-8 validation kernel choice
- Host / JDK: Apple M2 Pro (aarch64, NEON 128-bit preferred species), OpenJDK 25.0.4.1 Homebrew build
- Method: in-process A/B of the two kernels over an identical byte stream, no production wiring

## Finding

For blocks containing high bytes, the scalar validator is roughly **6.4x faster** than the SIMD
`Utf8Lookup4` kernel -- not marginally faster, and not an open question.

Both variants were fed exactly the same input: every 64-byte block of `c++/jsonexamples/twitter.json`
containing at least one byte with the high bit set (2,284 of 9,867 blocks, 23.1%). Pure-ASCII blocks
reach neither kernel in stage 1, since classification has already proved them safe, so filtering to
them measures the population that actually decides the cost.

| kernel | median ns/pass | ns/block | MB/s |
|---|---|---|---|
| `ScalarUtf8` (current) | 156,125 | 68.4 | 936 |
| `Utf8Lookup4` (retired) | 997,417 | 436.7 | 147 |

Median of 11 interleaved rounds (A,B,A,B; min-of-2 within each round; both paths cross-warmed 15x in
one JVM so host drift favours neither). Reproduced at 6.389x and 6.419x across independent JVM runs.

## Correction to the original claim

This entry began life transcribed from the in-code rationale comments -- "a branchy scalar scan over a
bulk-copied block is ~35% faster stage-1 on non-ASCII corpora", with no host, JDK or command attached.
The direction was right. The magnitude was off by nearly twenty times. Anyone quoting "~35%" from old
comments is understating the case against reviving the SIMD path by an order of magnitude: the burden is
now a ~5.4x regression, not a coin flip waiting on the next Vector-API improvement.

## Scope limits

- **Kernel ratio, not an end-to-end prediction.** Stage 1 validates only the ~23% of blocks that carry
  high bytes, interleaved with classification work, so nothing here licenses "stage 1 could be 6x
  faster" in either direction.
- **No behavioural claim.** `ScalarUtf8DifferentialTest` already asserts the two validators agree on
  every generated input, including malformed sequences. This was purely a speed comparison.
- **Mechanism NOT established.** This run measured a ratio, not a cause. It deliberately does *not*
  endorse the explanation carried in the old comments ("`rearrange`-based byte shifts and materialising
  `lanewise` ops dominate"). ~1,600 cycles per 64 bytes sits well past what that account needs to
  explain, so cheaper alternatives belong on the list: per-call garbage from failed escape analysis
  (`com.sun.management.ThreadMXBean.getThreadAllocatedBytes` around one pass of each variant settles it
  in minutes), a method too large to inline (`-XX:+UnlockDiagnosticVMOptions -XX:+PrintInlining`,
  grepping `checkNextInput`), or a genuine mask-spill sequence. If the cause gets attributed later,
  write it up as its own entry rather than editing the ratio above -- these numbers stand regardless of
  why.

## Consequence for the dead class

`Utf8Lookup4` has zero production callers. It should still **not** be deleted: it is the reference
oracle `ScalarUtf8DifferentialTest` compares the live path against, and removing it would blind the
suite that keeps scalar validation honest. Reclassify it -- correctness fixture, not performance
candidate.

## Repro

Scratch harness under `build/probe/` (untracked, deliberately outside the shipped suite: it exists to
retire a claim, not to guard a property):
`build/probe/org/simdjson/generic/stage1/Utf8KernelProbe.java`

```
javac --release 25 --add-modules jdk.incubator.vector -cp build/classes/java/main \
      -d build/probe-classes build/probe/org/simdjson/generic/stage1/Utf8KernelProbe.java
java --add-modules jdk.incubator.vector -cp build/classes/java/main:build/probe-classes \
     org.simdjson.generic.stage1.Utf8KernelProbe c++/jsonexamples/twitter.json
```
