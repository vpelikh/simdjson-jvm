// C++ simdjson baseline driver for the Java port's benchmark comparison.
//
// Parses each corpus file with the DOM API and reports throughput in GB/s, matching the metric the
// Java ParseBenchmark reports. Build and run via run-baseline.sh, which passes the singleheader
// include directory and the corpus files.
//
// Output format (parsed by org.simdjson.benchmark.baseline.CppBaselineComparison):
//   <file> iters=<n> checksum=<c> <gigabytes-per-second> GB/s

#include "simdjson.h"

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <string>

using namespace simdjson;

int main(int argc, char **argv) {
  if (argc < 3) {
    std::fprintf(stderr, "usage: %s <jsonfile> <iterations>\n", argv[0]);
    return 2;
  }
  const char *filename = argv[1];
  const int iterations = std::atoi(argv[2]);
  if (iterations <= 0) {
    std::fprintf(stderr, "iterations must be positive\n");
    return 2;
  }

  padded_string json;
  if (auto error = padded_string::load(filename).get(json)) {
    std::fprintf(stderr, "load failed for %s: %s\n", filename, error_message(error));
    return 1;
  }

  dom::parser parser;
  if (auto error = parser.allocate(json.size())) {
    std::fprintf(stderr, "allocate failed: %s\n", error_message(error));
    return 1;
  }

  // Warm up the parser and the pages.
  for (int i = 0; i < 5; i++) {
    dom::element doc;
    auto error = parser.parse(json).get(doc);
    (void)doc;
    (void)error;
  }

  const auto start = std::chrono::steady_clock::now();
  size_t checksum = 0;
  for (int i = 0; i < iterations; i++) {
    dom::element doc;
    if (auto error = parser.parse(json).get(doc)) {
      std::fprintf(stderr, "parse failed: %s\n", error_message(error));
      return 1;
    }
    checksum += doc.is_object() ? 1 : 0;
  }
  const auto end = std::chrono::steady_clock::now();

  const double seconds = std::chrono::duration<double>(end - start).count();
  const double gigabytes_per_second =
      (static_cast<double>(json.size()) * iterations) / (seconds * 1e9);
  std::printf("%s iters=%d checksum=%zu %.3f GB/s\n", filename, iterations,
              checksum, gigabytes_per_second);
  return 0;
}