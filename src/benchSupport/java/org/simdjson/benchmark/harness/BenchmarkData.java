package org.simdjson.benchmark.harness;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Locates and loads the benchmark corpus.
 *
 * <p>Port of the data plumbing behind {@code json_benchmark/constants.h}: the C++ benchmarks read
 * their inputs from {@code SIMDJSON_BENCHMARK_DATA_DIR}, populated from the simdjson-data
 * repository (see {@code c++/jsonexamples/CMakeLists.txt}). This class mirrors that contract and
 * additionally falls back to the files that ship with the port under {@code c++/jsonexamples}
 * and to {@code build/benchmark-data}, so the suite runs out of the box.
 *
 * <p>Resolution order for a data file:
 * <ol>
 *   <li>{@code -DSIMDJSON_BENCHMARK_DATA_DIR=&lt;dir&gt;} system property,</li>
 *   <li>{@code SIMDJSON_BENCHMARK_DATA_DIR} environment variable,</li>
 *   <li>{@code build/benchmark-data} (populated by the {@code downloadBenchmarkData} Gradle task),</li>
 *   <li>{@code c++/jsonexamples} (the files committed with the port).</li>
 * </ol>
 */
public final class BenchmarkData {

    /** The file names used by the C++ benchmark suite (json_benchmark/constants.h). */
    public static final String TWITTER_JSON = "twitter.json";
    public static final String NUMBERS_JSON = "numbers.json";
    public static final String AMAZON_CELLPHONES_NDJSON = "amazon_cellphones.ndjson";
    public static final String CITM_CATALOG_JSON = "citm_catalog.json";
    public static final String GSOC_2018_JSON = "gsoc-2018.json";
    public static final String RANDOM_JSON = "random.json";

    private static final List<Path> SEARCH_DIRS = searchDirs();

    private BenchmarkData() {
        // utility class
    }

    private static List<Path> searchDirs() {
        List<Path> dirs = new ArrayList<>();
        String property = System.getProperty("SIMDJSON_BENCHMARK_DATA_DIR");
        if (property != null && !property.isBlank()) {
            dirs.add(Path.of(property));
        }
        String env = System.getenv("SIMDJSON_BENCHMARK_DATA_DIR");
        if (env != null && !env.isBlank()) {
            dirs.add(Path.of(env));
        }
        dirs.add(Path.of("build", "benchmark-data"));
        dirs.add(Path.of("..", "c++", "jsonexamples"));
        dirs.add(Path.of("c++", "jsonexamples"));
        return List.copyOf(dirs);
    }

    /**
     * Resolve a corpus file across the configured search directories.
     *
     * @param name the file name, e.g. {@code twitter.json}
     * @return the path to an existing, non-empty file
     * @throws IllegalStateException if the file cannot be found
     */
    public static Path resolve(String name) {
        for (Path dir : SEARCH_DIRS) {
            Path candidate = dir.resolve(name);
            if (Files.isRegularFile(candidate) && size(candidate) > 0) {
                return candidate;
            }
        }
        throw new IllegalStateException(
                "benchmark data file '" + name + "' not found in " + SEARCH_DIRS
                        + "; run './gradlew downloadBenchmarkData' or set SIMDJSON_BENCHMARK_DATA_DIR");
    }

    private static long size(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return -1;
        }
    }

    /** Load a corpus file as raw UTF-8 bytes. */
    public static byte[] loadBytes(String name) {
        try {
            return Files.readAllBytes(resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException("could not read benchmark data '" + name + "'", e);
        }
    }

    /** Load a corpus file as a {@link String} (UTF-8). */
    public static String loadString(String name) {
        return new String(loadBytes(name), StandardCharsets.UTF_8);
    }

    /** Load a corpus file from the classpath, falling back to the filesystem. */
    public static byte[] loadBytesOrDefault(String name) {
        Path path = null;
        for (Path dir : SEARCH_DIRS) {
            Path candidate = dir.resolve(name);
            if (Files.isRegularFile(candidate) && size(candidate) > 0) {
                path = candidate;
                break;
            }
        }
        if (path != null) {
            return loadBytes(name);
        }
        try (InputStream in = BenchmarkData.class.getResourceAsStream("/benchmark-data/" + name)) {
            if (in == null) {
                throw new IllegalStateException("benchmark data file '" + name + "' not found");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("could not read benchmark data '" + name + "'", e);
        }
    }
}