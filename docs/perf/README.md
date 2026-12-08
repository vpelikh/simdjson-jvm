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
| [0002](0002-simd8-wrapper-allocation-tax.md) | Per-operation vector wrapper allocation dominated stage 1 | stage 1 / vectors | landed |
| [0003](0003-stage1-scalar-utf8-beats-vector-lookup4.md) | Scalar UTF-8 validation beat the vectorised lookup4 kernel on arm64 | stage 1 / utf-8 | landed (pre-documentation claim) |
| [0004](0004-flat-goto-stage2-walk-is-slower.md) | Replacing the recursive stage-2 walk with a flat state machine lost | stage 2 / walk | dead end |
| [0005](0005-tapetype-fromtag-cloned-values.md) | `TapeType.fromTag` scanned `values()`, cloning the enum array per element | dom navigation | landed |
| [0006](0006-zmij-digit-core-no-allocation-per-number.md) | Shortest-decimal rendering allocated per formatted number | numbers | landed (no JMH delta recorded) |
| [0007](0007-eager-key-decoding-in-dom-iteration.md) | Iterating object values decoded every member name eagerly, so the lazy DOM allocated more than Jackson's eager tree build | dom navigation | landed |

## Conventions

- Number files `NNNN-kebab-slug.md` in the order findings are recorded; never renumber.
- One finding per file. If a later measurement supersedes one, add a new file and set the old one's
  status to `superseded by NNNN` — do not rewrite history.
- Every file states **provenance**: figures copied from a commit body, output of the repro command
  in the file itself, or an in-code claim that predates this directory (marked as needing
  re-measurement). Do not let an estimate silently become a measurement.
- Numbers need host, JDK and the JMH invocation, so a later run can tell "different machine" from
  "different code".
- Negative results belong here too, ideally before someone spends a week reproducing them.
