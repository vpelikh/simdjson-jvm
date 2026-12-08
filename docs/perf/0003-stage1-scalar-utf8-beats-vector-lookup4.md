# 0003. Scalar UTF-8 validation beat the vectorised lookup4 kernel on arm64

- Status: landed design choice, **claim predates this directory** — needs re-measurement before
  being treated as current fact
- Area: stage 1 / UTF-8 validation
- Provenance: transcribed from the in-code rationale comments, not from a benchmark run recorded
  anywhere. No host, JDK or JMH invocation was captured. Numbers below are the claim's own words.

## Claim as recorded in the source

`JsonStructuralIndexer` selects a **scalar** UTF-8 validator (`ScalarUtf8`) over the SIMD
`Utf8Lookup4` kernel for the non-ASCII path, on the grounds that:

- the SIMD version was slower on arm64/NEON, because its `rearrange`-based byte shifts and the
  materialising `lanewise` operations dominate the block;
- a branchy scalar scan over a bulk-copied block measured about **35% faster** for stage 1 on
  non-ASCII corpora (twitter), and never slower on ASCII ones.

`Utf8Lookup4` carries a related remark: its formulation measured about **2x stage-1 tax** on
string-heavy inputs, because the JIT cannot keep the intermediate values in registers.

## Why this file exists

The claim is load-bearing — it explains why a supposedly-SIMD parser validates UTF-8 with a scalar
loop, and someone will eventually try to "restore" the SIMD path. Until then it is explicitly marked
as **unverified folklore**: no commit, benchmark output or profile backs the 35%/2x figures, and the
JIT and Vector API have moved since it was written.

## What to do before acting on it

Re-measure both kernels side by side on the current toolchain, per
[0001](0001-jackson-baseline-and-axis-decomposition.md)'s rules (same host, stated JDK, named suite,
plus allocation):

```bash
./gradlew jmh -Pjmh.include='Stage1' -Pjmh.profilers=gc
# and lane-width sensitivity, since NEON species drives the rearrange cost:
./gradlew jmh -Pjmh.include='Stage1' -Pvector.bits=256
```

Update this file with host/JDK/command and the outcome — including "the SIMD kernel is still slower",
which is a perfectly good result to record. If the SIMD path ever wins, this note is superseded by a
new numbered file rather than edited away.

See also [0004](0004-flat-goto-stage2-walk-is-slower.md) for another arm64-specific result that only
holds until the next re-measurement.
