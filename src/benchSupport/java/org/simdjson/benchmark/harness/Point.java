package org.simdjson.benchmark.harness;

/**
 * A benchmark point/coordinate: three doubles plus optional extra fields.
 *
 * <p>1:1 port of the C++ {@code json_benchmark::point} ({@code json_benchmark/point.h}) used by the
 * {@code kostya}, {@code large_random} and {@code largerandom} workloads.
 */
public record Point(double x, double y, double z) {

    @Override
    public String toString() {
        return x + "," + y + "," + z;
    }
}