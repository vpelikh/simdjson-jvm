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
- **The CI history covers AVX2 and NEON, not AVX-512** -- see the section below. It corroborates the
  direction on two ISA families but cannot answer the wider-lane question, because the runners do not
  provide wider lanes. See "Independent CI evidence" below.

## Independent CI evidence (two ISAs, recovered from the Actions history)

The A/B was already wired into continuous integration: `wide-benchmark.yml` loops
`-Pstage2.walk={recursive,flat}` over four corpora at `-f 2 -i 5`, giving `Cnt 10` per cell with 95%
confidence intervals, on an x86-64 job and an arm64 job, for every push touching `src/main/java/org/simdjson/**`.
Recovered from the latest successful run (`48085157372`, pushed revision `5724558`). Delta is flat minus
recursive, in throughput; `|z| > 2` marks a difference outside the paired intervals:

| corpus | benchmark | x86-64 (AVX2) | arm64 (NEON) |
|---|---|---|---|
| citm_catalog | full parse | **-12.5%** (z=-7.2) | **-10.3%** (z=-4.0) |
| citm_catalog | stage1And2 | **-12.5%** (z=-5.6) | **-10.2%** (z=-3.8) |
| numbers.json | full parse | -1.3% (z=-0.8, ns) | **-7.6%** (z=-11.3) |
| numbers.json | stage1And2 | **-4.7%** (z=-2.1) | **-7.3%** (z=-16.5) |
| twitter.json | full parse | -3.7% (z=-1.7, ns) | **-5.1%** (z=-2.6) |
| twitter.json | stage1And2 | **-6.6%** (z=-6.2) | -6.4% (z=-1.5, ns) |
| gsoc-2018 | full parse | +2.9% (z=+1.1, ns) | **+4.0%** (z=+2.8) -- *flat faster* |
| gsoc-2018 | stage1And2 | +4.7% (z=+1.0, ns) | -0.4% (z=-0.4, ns) |

Two independent confirmations and one correction:

1. **Corpus-dependence reproduces on hardware I did not use.** `citm_catalog` carries a ~10-12.5% penalty on
   both ISAs, far outside the intervals; several other cells are statistically indistinguishable from zero;
   and on x86 nothing about `twitter.json` full parse clears significance (-3.7%, z=-1.7). This is the same
   structure tonight's local medians showed, from a different machine family, JDK build and runner class.
2. **"Consistently slower" is wrong even including the favourable case.** On arm64 full parse, `gsoc-2018` is
   significantly *negative* (+4.0% throughput for flat, z=+2.8): under one configuration the flat walk
   genuinely wins. The old prose labelled such cases "(parity)", which hid the sign.
3. Both sides agree the recursive default stays. What changed is the stated reason: not uniform superiority,
   but winning on the documents where dispatch density actually bites.

Caveats that travel with this table. These are again **whole-parse** figures, so the stage-2 dilution limit
above applies unchanged -- the CI numbers bound nothing about per-walk cost either. The run reflects the
`5724558` revision, not this branch. And the shared-runner noise visible in the wide confidence intervals
(`numbers.json` stage1And2 ±45.2 ops/s on x86 against ±29.0 recursive) is why single-point reads of this
table would be over-reading it; only the significant cells say anything.

## The wider-lane question, answered from the archived runs

That was the whole reason `be1974c` shipped this workflow -- whether 512-bit lanes amortise the flat walk's
per-token dispatch and flip the verdict -- and it is answerable from nine completed runs with no new
measurement. Each job's CPU-feature step prints `/proc/cpuinfo`; grouping the strictly-paired within-run
ratios by what those hosts really expose gives six runs on genuine AVX-512 images (`avx512f/bw/cd/dq/vl/
ifma/vbmi`) and three on AVX2-only:

| corpus | benchmark | AVX-512 host (median, n=6) | AVX2-only host (median, n=3) |
|---|---|---|---|
| citm_catalog | full parse | **-10.5%** (-12.0 .. -7.8) | **-12.4%** (-12.5 .. -10.9) |
| citm_catalog | stage1And2 | **-13.9%** (-18.0 .. -11.2) | **-12.5%** (-12.5 .. -11.2) |
| twitter.json | full parse | **-6.2%** (-8.9 .. -1.7) | -3.7% (-5.0 .. -3.4) |
| twitter.json | stage1And2 | **-7.2%** (-8.9 .. -4.6) | -4.7% (-6.6 .. -3.5) |
| numbers.json | full parse | -0.5% (-2.6 .. +0.4) | -1.5% (-1.7 .. -1.3) |
| numbers.json | stage1And2 | -2.5% (-4.4 .. +3.5) | -3.8% (-4.7 .. -3.7) |
| gsoc-2018 | full parse | **+0.9%** (-5.5 .. +3.1) | **+1.6%** (+0.1 .. +2.9) |
| gsoc-2018 | stage1And2 | +0.1% (-1.6 .. +3.5) | +1.0% (-2.4 .. +4.7) |

Every ratio is computed inside a single job, where both arms share one physical host, so absolute cross-host
throughput differences cancel entirely -- they are enormous, the same corpus reading 1238 vs 696 ops/s on
different VM generations -- and pooling raw scores across hosts before dividing once compares machines rather
than code paths. That is precisely how my first pass over these logs behaved.

Conclusions:

1. **Wider lanes do not rescue the flat walk.** On AVX-512 hosts the heavy cases stay firmly negative
   (`citm_catalog` -10.5% parse / -13.9% combined; `twitter` -6.2/-7.2%), and where AVX-512 differs from
   AVX2-only it is by being *worse* for flat, not better. The hypothesis that motivated `be1974c` is refuted
   at the pipeline level, and the recursive default now rests on paired CI data spanning AVX2, AVX-512 and
   arm64/NEON instead of one M2 box. As before, these bound nothing about per-walk cost.
2. **`gsoc-2018` mildly favours flat at every lane width** -- positive in all four groupings (+0.1..+1.6%) --
   but individual runs reach -5.5%, so it reads as "no penalty observed here", not "flat wins".
3. `numbers.json` stays inside roughly +/-4% with many near-zero runs: a weak case either way.

**Withdrawn.** An earlier revision of this section asserted that "across nine green runs, no AVX-512 host has
ever been measured" and that the matrix label `x86-64 (AVX2/AVX-512)` oversold the runners. Both statements
were wrong: the hosted fleet is genuinely heterogeneous and the label is accurate. They survived because two
instrumentation errors compounded, and each error looked like a clean result at the time:

- **Echoed script text read as program output.** The runner prefixes every echoed command line with the ANSI
  colour sequence `\033[36;1m`. Filtering on substrings alone therefore matched the pattern text inside the
  feature grep itself (`grep -m1 -o 'avx512[a-z]*|avx2|...'`), once yielding "AVX-512 everywhere"; then,
  reading only truncated context windows around the step header, the opposite. Splitting each log line on the
  tab-delimited field and discarding colour-prefixed lines leaves only genuine program output -- which is what
  the host classes above are built from.
- **Cross-host pooling.** Averaging raw `ops/s` across VM generations and taking one ratio compared machines
  instead of code paths, so per-run ranges are published beside every median.

Recovering these tables:

```bash
RUN=$(gh run list --workflow "Wide-host benchmark" --branch main --status success --limit 1 \
      --json databaseId -q '.[0].databaseId')
JOB=$(gh run view "$RUN" --json jobs -q '.jobs[] | select(.name|test("x86")) | .databaseId')
gh run view --log --job "$JOB"     # read the "===== stage2.walk=..." sections
```

A trap for whoever reruns that: bounding the extract by "everything after `walk=flat`" silently mixes in the
*next* step, which reruns `ParseBenchmark` on the default arm right after the loop -- it showed up as an
impossible `citm` pair where flat equalled recursive (-1.3% vs the true -12.5%). Each arm must be bounded to
its own eight result rows.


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
