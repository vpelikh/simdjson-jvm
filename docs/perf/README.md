# Performance findings

One file per finding. Each records what was suspected, how it was localised, the measured delta,
and what to make of it next time — including the negative results, which are the expensive ones to
rediscover.

This directory holds *narrative measurements* only. How to run benchmarks and profilers stays in
[`src/jmh/BENCHMARKS.md`](../../src/jmh/BENCHMARKS.md); the code keeps only the mechanism comments
needed to avoid a wrong "optimisation" later, and links here for the numbers.

## Index

| # | Finding | Area | Status |
|---|---|---|---|
| [0001](0001-jackson-baseline-and-axis-decomposition.md) | Library gaps conflate parse pipeline with traversal representation | benchmarking | methodology |
| [0002](0002-simd8-wrapper-allocation-tax.md) | Per-operation vector wrapper allocation dominated stage 1 | stage 1 / vectors | landed; wrapper tax reproduced over five launches (median 4.73x), helpers at parity vs raw |
| [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md) | Vectorised lookup4 UTF-8 validation allocates ~1 kB of scratch per validated block (exact JVM accounting) | stage 1 / utf-8 | allocation measured live; all ratios retracted |
| [0004](0004-flat-goto-stage2-walk-is-slower.md) | Replacing the recursive stage-2 walk with a flat state machine lost where detectable (local ~-6.5/-10%; CI -10 to -12.5% on citm_catalog; several cells indistinguishable, one favours flat) | stage 2 / walk | dead end; recursive confirmed on AVX2, AVX-512 and NEON |
| [0005](0005-tapetype-fromtag-cloned-values.md) | `TapeType.fromTag` scanned `values()`; scan cost confirmed live, clone elided by escape analysis | dom navigation | landed; ~2x ratio directional, allocation live |
| [0006](0006-zmij-digit-core-no-allocation-per-number.md) | Shortest-decimal rendering allocated per formatted number | numbers | landed, measured (-85% B/value exact; timing gains directional) |
| [0007](0007-eager-key-decoding-in-dom-iteration.md) | Iterating object values decoded every member name eagerly, so the lazy DOM allocated more than Jackson's eager tree build | dom navigation | landed; ~75-90 B/member exact, ns/member directional |

## Conventions

- Number files `NNNN-kebab-slug.md` in the order findings are recorded; take the next free id and
  never renumber anything already referenced. Do not reserve ids speculatively for work sitting on
  another branch -- that invents gaps and hands someone else a number that is already taken.
- One finding per file. When a finding turns out wrong, distinguish two cases:
  - **the entry held a real measurement** (numbers reproducible under a stated host, JDK and
    command): append a dated `## Superseded by NNNN` section stating what the later run found, and
    edit only the Status header. Overwriting such a figure destroys data that stays true for the
    conditions it names, and side-by-side entries are what reveals a result as platform-specific.
  - **the entry held an unsourced assertion** transcribed from code comments or memory, with no
    method attached: there is no datum to preserve, so replace it in place with the measurement and
    keep a single line recording what was previously claimed and how far off it was. Splitting this
    into a second entry only gives baseless prose a permanence it never earned, leaves the wrong
    figure as the headline sentence people skim and quote, and costs a file per correction.
- Prose uses an em dash (—); earlier files also contain bare `--`, which GitHub renders literally. Convert opportunistically when editing a file, without sweeping unrelated ones.
- Every file states **provenance**: figures copied from a commit body, output of the repro command
  in the file itself, or an in-code claim that predates this directory (marked as needing
  re-measurement). Do not let an estimate silently become a measurement.
- Numbers need host, JDK and the JMH invocation, so a later run can tell "different machine" from
  "different code".
- Negative results belong here too, ideally before someone spends a week reproducing them.
| [0008-string-scanner-stop-character-test](0008-string-scanner-stop-character-test.md) | Replacing the string scanner's three stop-char tests with one `testMasterMask` wins | stage 2 / string scanning | landed on this branch; measured claim pending re-run against merged main |
| [0009-removing-checks-not-touches-does-not-pay](0009-removing-checks-not-touches-does-not-pay.md) | Removing validator checks the scanner never touches buys nothing measurable | stage 2 / validator | dead end; directional |
| [0008](0008-string-scanner-stop-character-test.md) | Fusing the quote and backslash stop tests into one mask extraction won (gsoc +8.3%, twitter +4.2%, citm +2.4%; scalar control flat) | stage 2 / string unescaping | landed (#9), replicated vs `main` |
| [0009](0009-removing-checks-not-touches-does-not-pay.md) | Removing bounds checks and instructions the scanner never touches bought nothing measurable | stage 1 / structural-index writes | dead end (negative result, not merged) |
| [0010](0010-cached-quote-positions-from-stage-one.md) | Caching stage 1's quote/escape masks for stage 2 costs more traffic than the stop test it skips (median string fits one vector width) | stage 1 → 2 interface | not built (ceiling analysis) |
