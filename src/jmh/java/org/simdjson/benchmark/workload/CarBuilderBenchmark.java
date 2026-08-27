package org.simdjson.benchmark.workload;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import org.simdjson.builder.JsonBuilder;

import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/car_builder/benchmark_car_builder.cpp}: serialize a random list of car
 * records with the JSON builder API.
 *
 * <p>The C++ benchmark generates 100 000 random cars, serializes them through
 * {@code simdjson::builder::string_builder}, and reports throughput over the resulting JSON volume.
 * The Java port uses the builder API ({@link JsonBuilder}), which is the port's analogue of
 * {@code string_builder}; the {@code tire_pressure} array exercises the double formatting path,
 * just as in C++ ({@code used to bench to_chars()}).
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class CarBuilderBenchmark {

    /** The C++ benchmark builds 100 000 cars. */
    @Param({"100000"})
    public int count;

    private Car[] cars;
    private int volume;

    /** Port of the C++ {@code Car} struct (make, model, year, tire_pressure). */
    public record Car(String make, String model, long year, double[] tirePressure) {
    }

    @Setup(Level.Trial)
    public void setup() {
        cars = generateRandomCars(count);
        JsonBuilder probe = new JsonBuilder();
        serialize(probe, cars);
        volume = probe.toString().length();
    }

    @Benchmark
    public int run(Blackhole bh) {
        JsonBuilder sb = new JsonBuilder(new org.simdjson.builder.JsonStringBuilder(volume + 64));
        int size = serialize(sb, cars);
        bh.consume(size);
        return size;
    }

    /** Port of {@code serialize(sb, cars)}. */
    private static int serialize(JsonBuilder sb, Car[] cars) {
        sb.beginArray();
        for (Car car : cars) {
            sb.addObjectValue();
            sb.addField("make", car.make());
            sb.addField("model", car.model());
            sb.addField("year", car.year());
            sb.addKey("tire_pressure").addArrayValue();
            for (double pressure : car.tirePressure()) {
                sb.addValue(pressure);
            }
            sb.endArray();
            sb.endObject();
        }
        sb.endArray();
        sb.finish();
        return sb.internals().size();
    }

    /** Port of {@code generate_random_cars}. */
    public static Car[] generateRandomCars(int count) {
        String[] makes = {"Toyota", "Honda", "Ford", "BMW", "Mazda"};
        String[] models = {"Camry", "Civic", "Focus", "320i", "3"};
        Random rng = new Random(42);
        Car[] cars = new Car[count];
        for (int i = 0; i < count; i++) {
            cars[i] = new Car(
                    makes[rng.nextInt(makes.length)],
                    models[rng.nextInt(models.length)],
                    2000 + rng.nextInt(26),
                    new double[]{
                            30.0 + rng.nextDouble() * 15,
                            30.0 + rng.nextDouble() * 15,
                            30.0 + rng.nextDouble() * 15,
                            30.0 + rng.nextDouble() * 15});
        }
        return cars;
    }
}