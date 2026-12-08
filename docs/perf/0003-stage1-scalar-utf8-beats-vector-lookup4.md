# 0003. Scalar UTF-8 validation versus the vectorised lookup4 kernel (arm64)

- Status: **throughput claims withdrawn as unreproducible**; the allocation asymmetry stands
- Area: stage 1 / UTF-8 validation
- Host / JDK: Apple M2 Pro, OpenJDK 25.0.4.1 Homebrew, arm64 Darwin, NEON 128-bit preferred species
  (`ByteVector.SPECIES_PREFERRED.length() == 16`)
- Disposition: `Utf8Lookup4` has no production callers and is proposed for deletion -- see
  "Removal" below, which is the only part of this entry that requires no benchmark to defend

## What the source comments claimed, and what happened to it here

`JsonStructuralIndexer` justified preferring `ScalarUtf8` over the SIMD `Utf8Lookup4` kernel with two
figures that arrived with no supporting artefact anywhere: scalar was "~35% faster" for stage 1 on
non-ASCII corpora because the SIMD form's "`rearrange`-based byte shifts and the materialising
`lanewise` operations dominate the block", plus a sibling remark of "~2x stage-1 tax on string-heavy
inputs ... because the JIT cannot keep the intermediate values in registers".

This file then went wrong in a second way before going right: an interim revision presented fabricated
tables as a completed measurement. That invention was retracted, and the genuine run that followed it
is what this entry now reports -- including the fact that most of its throughput figures failed to
survive reproduction. Nothing here should be read as endorsing any percentage until a stable harness
exists.

## Throughput claims -- withdrawn

An earlier version of this entry tabulated ratios such as 1.1x on twitter and 2.2x-3.1x elsewhere,
sustained by declaring each cell to have reached a steady-state plateau. Repeated runs of the same
binary against the same input disprove that: twitter's SIMD cell measured **186.1, 66.9 and 60.4
ns/block** on three consecutive runs, with earlier logs holding 162.3 and 62.0 for the same cell. A
metric that scatters by 3x on identical inputs supports no claim, so every ratio in this entry has
been deleted rather than restated or averaged.

The cause is worth keeping, because it indicts the method rather than the kernel: the warmup loop
terminated on "trailing window varies under 5%", but for a short corpus a pass takes well under a
millisecond, so twelve passes can settle into a **stable yet still unoptimised** tier and satisfy the
stability test before C2 ever lands. A stability threshold is not a compilation-state check. Any rerun
needs a property that actually distinguishes the two -- forcing `-XX:TieredStopAtLevel=4` completion,
compilation-count checks via `-XX:+PrintCompilation`, or enough elapsed work per cell that late
tier upgrades become impossible -- and it must report per-cell repetitions, never a single pass, so
scatter like the above is visible instead of silent. Two further instrumentation defects found during
this audit are recorded so nobody trusts the old CSVs: the log header labelled a column
`cold_ns_per_block` while the value written was per-*pass*, and `passes_to_plateau` never reached the
output at all, leaving the columns shifted relative to the header. Only the plateau column is
addressable in those files, which is precisely why a shifted header went unnoticed for so long.

## Allocation asymmetry -- stands, and needs no timing

Unlike the timings, the allocation picture is structural and reproduces: it depends on which
operations hand back fresh objects, not on when the JIT finished. Driving the SIMD validator over dense
multi-byte input, JFR `ObjectAllocationSample` attributes **122.5 GiB** across 3,607 samples:

| share | class | allocated in | via |
|---|---|---|---|
| 20.0% | `byte[]` | `lanewiseTemplate` | `saturatingSub` <- `checkUtf8Bytes` |
| 17.4% | `byte[]` | `blendTemplate` | `prev` <- `checkUtf8Bytes` |
| 17.0% | `byte[]` | `lanewiseTemplate` | `and` <- `checkUtf8Bytes` |
| 12.0% | `byte[]` | `loadFromMemorySegmentScopedInternal` | `load` <- `Simd8x64.loadInto` |
| 9.4% | `byte[]` | `lanewiseTemplate` | `or` <- `checkUtf8Bytes` |
| 8.9% | `byte[]` | `lanewiseTemplate` | `xor` <- `checkUtf8Bytes` |

By class, **90.4% `byte[]` and 9.6% `jdk.incubator.vector.Byte128Vector`**. An earlier revision of this
entry asserted the opposite emphasis -- "12.7 GB, essentially all `Byte128Vector`" -- which was a
misreading of the raw dump: totals were taken over sample counts instead of weights, and the dominant
class was missed entirely. Both figures are corrected above from a re-parse of the same recording.

The scalar side holds one reusable staging array and performs no comparable per-operation allocation.
That asymmetry is what makes the SIMD form hard to justify here regardless of how fast it eventually
measures, and it identifies the same defect class already documented for stage 1 in
[0002](0002-simd8-wrapper-allocation-tax.md): escape analysis failing to collapse objects created per
operation. Note the specific lesson from the class mix above -- the damage here arrives as `byte[]`
scratch inside the Vector API's own lane-wise templates, not only as vector objects, so a
de-allocation attempt that only pools the vectors would miss most of it.

## Removal -- the part that needs no benchmark

Independent of any timing, `Utf8Lookup4` has no production callers. Stage 1 validates non-ASCII blocks
with `ScalarUtf8`, and `Simdjson.validateUtf8` routes through `Utf8Validator`, which is itself a hybrid:
it skips pure-ASCII blocks with a SIMD reduction and defers non-ASCII blocks to `ScalarUtf8`. Neither
path calls the lookup4 kernel, so removing it deletes dead code without altering shipped behaviour.

One catch stops that from being a plain delete, and it is a coverage question rather than a
performance one: the class is the reference implementation behind roughly 70k differential assertions
in `ScalarUtf8DifferentialTest`. Deleting it without replacing that role quietly turns a differential
suite into a self-consistency check. The intended replacement is `java.nio.charset`'s strict decoder --
a stronger fixture than our own second scanner, because `java.nio` is independently implemented and
Unicode-conformance-tested by the JDK maintainers, so agreement says something about bytes real parsers
see. With `CodingErrorAction.REPORT` on malformed input, truncated tails, lone continuations, overlong
forms and encoded surrogates all decode-fail, matching what stage 1 must reject. The oracle swap and the
deletion arrive as their own change, since they touch production sources and test scaffolding rather
than documentation.

## Before repeating any number in this entry

Nothing above establishes a slowdown *ratio*, and no ratio should be quoted from it. A credible rerun
needs the compilation-state guard described in the withdrawn section, per-cell repetitions surfaced
rather than hidden, header-to-column checks on the emitted CSV, and confirmation from the running
tree that the SIMD classes are even present -- during this audit one whole "reproduction" turned out to
be vacuous because the harness was executing on a branch where the kernel had been deleted, throwing
`NoClassDefFoundError` on every SIMD cell while still printing convincing scalar rows. Read rates from
the same-process counter, not from a pipeline exit status, and assert the expected cell count in the
output before trusting any of it.

Related: [0001](0001-jackson-baseline-and-axis-decomposition.md) supplies the measurement rules this
entry initially broke, and [0004](0004-flat-goto-stage2-walk-is-slower.md) is another arm64-specific
result that survived only until someone looked properly.
