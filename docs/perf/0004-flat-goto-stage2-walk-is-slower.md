# 0004. A flat goto-style stage-2 walk loses where it can be detected at all

- Status: dead end, **re-replicated** (2026-12-09, five independent launches per arm): the penalty is
  real on two of four corpora and undetectable on the other two -- roughly half the magnitude this
  entry previously claimed, and nothing like "consistently slower"
- Area: stage 2 / structural-index walk
- Variant under test: `be1974c` (`feat(stage2): add flag-gated flat (C++ is_array) walk and wide-host
  A/B harness`). The gate survives at HEAD: `-Dsimdjson.stage2.walk=flat` selects
  `JsonIterator.walkDocumentFlat`, read once at class init, so one jar serves both arms
- Provenance: everything below comes from runs performed on 2026-12-09 on this machine; commands and
  raw medians are given so the numbers can be re-derived

## Idea that was tried

Upstream C++ models the stage-2 walk as containers pushing/popping scope, and offers a flat variant:
one loop over structural indexes with a `switch (state)` dispatching on open containers, driven by an
`is_array` buffer (a bool per nesting depth) instead of the call stack. The port had avoided
`is_array` because its recursive walk (`objectBegin`/`arrayBegin` each owning their continuation loop)
encodes the continuation in the call stack for free.

## Correction of the record

This entry previously reported a *single* launch per arm ("one binary, two JVM invocations per corpus")
and, on that basis, published penalties of +16.2% / +21.6% and a status line reading "magnitude
quantified ... consistently slower". With repetition the picture is materially weaker, so both the
prose and the numbers need correcting rather than restating:

- the "loses 13-25%" magnitudes did not survive relaunching; where a penalty is real it is about
  **6-11%** of whole-parse time, roughly half the prior claim;
- "consistently slower" was wrong: on two of four corpora the launch ranges intersect completely, i.e.
  no penalty is detectable at all;
- the previous gsoc row was annotated "(parity)" while its own value favoured the flat arm, and the
  text three lines above said it was slower. Both readings were artifacts of n=1.

## Measured (five independent launches per arm)

Apple M2 Pro, OpenJDK 25.0.4.1, NEON 128-bit species. Same jar per arm; property set on the command
line before `-jar`. `JacksonMaterializeBenchmark -p impl=simdjson_dom`, one fork, 4 warmup + 6
measurement iterations of 500 ms, per-launch JSON captured. Machine carried load averages near 5
(a shared box), which inflates absolute times but applies to both arms.

| corpus | recursive median ops/s (launch range) | flat median ops/s (launch range) | Δ median | detectable? |
|---|---|---|---|---|
| twitter.json | 797.3 (792-845) | 778.5 (739-807) | -2.4% | ranges overlap -> no |
| citm_catalog.json | 423.7 (419-443) | 379.0 (373-396) | **-10.6%** | disjoint -> yes |
| gsoc-2018.json | 262.3 (258-278) | 264.2 (257-286) | +0.7% | ranges overlap -> no |
| numbers.json | 3,095.6 (3058-3160) | 2,894.7 (2860-2931) | **-6.5%** | disjoint -> yes |

Launch-to-launch spread ran 2-11% on this box even within an arm, which is what disqualifies the older
single-launch percentages: an effect of that size cannot separate noise at n=1.

Honest verdict: the flat walk does lose, but **only detectably on some documents, and by roughly a tenth
of whole-parse time**, not the quarter implied before. No mechanism is offered for which documents
qualify, because the obvious candidate is contradicted by these very numbers: nesting depth does not sort
them. `twitter.json` is plainly nested and lands entirely inside noise (-2.4%), while `numbers.json` --
comparatively shallow -- carries one of the two real penalties (-6.5%). Whatever separates them is not
nesting depth, and guessing further from four points would be invention, so it is left as an unexplained
split. The design conclusion stands in weakened form: on this host the recursive walk is never worse than
the flat state machine, and the flat variant buys nothing measurable.

## Not measured, and why it matters

Two limits should travel with this finding:

- **Whole-parse dilution.** Every number above compares full materialization pipelines, so a
  stage-2-local regression is attenuated by stage 1, allocation and validation. An attempt to subtract
  a `Stage1Benchmark` baseline from these figures produced residuals dominated by benchmark-scope
  differences rather than by the walk, so it was discarded rather than dressed up as a decomposition.
  The per-walk cost could therefore be larger than 6-11% of pipeline time without contradicting anything
  above; nothing here bounds it.
- **`wide-benchmark.yml` exists and was never consulted.** The `be1974c` commit shipped a workflow named
  for exactly the question that matters here -- whether the result flips on a wider ISA. If those
  recorded results exist anywhere, they speak to AVX-512 hosts, and NEON findings genuinely do not
  transfer: wider lanes amortise the same per-token dispatch over more structural indexes, so the
  state machine may look better there. That remains unconfirmed either way -- worth checking that
  workflow before treating any of this as ISA-general.

Reproduce:

```bash
./gradlew jmhJar -q
JAR=$(ls build/libs/*jmh.jar | head -1)
for mode in recursive flat; do for rep in 1 2 3 4 5; do
  SIMDJSON_BENCHMARK_DATA_DIR=$PWD/c++/jsonexamples java -Dsimdjson.stage2.walk=$mode \
    --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
    -jar "$JAR" JacksonMaterializeBenchmark -p impl=simdjson_dom -f 1 -wi 4 -w 500ms -i 6 -r 500ms \
    -rf json -rff out-$mode-$rep.json
done; done
```

The `FLAT_WALK` selector reads the property at class initialisation, so arms cannot share a process --
one launch per arm is inherent, which is precisely why five of them were needed to say anything.
