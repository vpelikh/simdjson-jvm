#!/usr/bin/env bash
# Builds and runs the C++ simdjson DOM-parse baseline used to compare the Java port against the
# reference implementation on the same machine.
#
# Usage:
#   src/jmh/cpp-baseline/run-baseline.sh [output-file] [iterations]
#
# Defaults: output build/results/jmh/cpp-baseline.txt, 2000 iterations per file.
#
# The corpus is resolved like the Java benchmarks: build/benchmark-data or c++/jsonexamples.
# On macOS, if the default CommandLineTools SDK fails to link (an Xcode/SDK version mismatch), the
# script retries with an Xcode SDK if one is present.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$repo_root"

out="${1:-build/results/jmh/cpp-baseline.txt}"
iterations="${2:-2000}"

singleheader="c++/singleheader"
if [[ ! -f "$singleheader/simdjson.cpp" ]]; then
  echo "error: $singleheader/simdjson.cpp not found (is the c++ submodule checked out?)" >&2
  exit 1
fi

# Resolve the corpus directory.
data_dir="build/benchmark-data"
if [[ ! -d "$data_dir" ]] || [[ -z "$(ls -A "$data_dir" 2>/dev/null)" ]]; then
  data_dir="c++/jsonexamples"
fi
files="${CORPUS_FILES:-twitter.json citm_catalog.json gsoc-2018.json numbers.json}"

bin_dir="build/cpp-baseline"
mkdir -p "$bin_dir" "$(dirname "$out")"
bin="$bin_dir/bench"

echo "compiling C++ baseline (singleheader: $singleheader) ..."
if ! c++ -O3 -std=c++20 -I "$singleheader" \
      src/jmh/cpp-baseline/bench.cpp "$singleheader/simdjson.cpp" -o "$bin" 2>"$bin_dir/build.log"; then
  # Retry with an explicit Xcode SDK (handles the CommandLineTools SDK mismatch on newer macOS).
  sdk=""
  for candidate in \
      /Applications/Xcode.app/Contents/Developer/Platforms/MacOSX.platform/Developer/SDKs/MacOSX.sdk \
      /Library/Developer/CommandLineTools/SDKs/MacOSX.sdk; do
    if [[ -d "$candidate" ]]; then sdk="$candidate"; break; fi
  done
  if [[ -z "$sdk" ]]; then
    echo "error: C++ baseline failed to compile (see $bin_dir/build.log)" >&2
    exit 1
  fi
  echo "retrying with SDK: $sdk"
  c++ -isysroot "$sdk" -O3 -std=c++20 -I "$singleheader" \
      src/jmh/cpp-baseline/bench.cpp "$singleheader/simdjson.cpp" -o "$bin"
fi

echo "running baseline over: $files" >&2
: > "$out"
for f in $files; do
  if [[ ! -f "$data_dir/$f" ]]; then
    echo "skipping missing $data_dir/$f" >&2
    continue
  fi
  "$bin" "$data_dir/$f" "$iterations" | tee -a "$out"
done

echo
echo "baseline written to $out"
echo "compare with: java -cp build/libs/simdjson-java-jmh.jar \\"
echo "  org.simdjson.benchmark.baseline.CppBaselineComparison $out build/results/jmh/results.json $data_dir"