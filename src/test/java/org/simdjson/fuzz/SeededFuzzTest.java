package org.simdjson.fuzz;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * Seeded random-test harness driving the {@link FuzzTargets} (the port of the C++
 * {@code fuzz/*.cpp} libFuzzer targets).
 *
 * <p>The C++ project runs its targets under libFuzzer/OSS-Fuzz (see {@code fuzz/Fuzzing.md});
 * this JVM analogue keeps the targets executable and reproducible in CI without a fuzzing
 * engine: a fixed set of seeds feeds structured, mutated and fully random inputs through every
 * target. The targets must never throw on arbitrary bytes (they return normally on error), so
 * the core invariant is "never crash". Targets that compare two results (NDJSON double parse,
 * UTF-8 SIMD vs scalar) additionally assert agreement.
 *
 * <p>When a Jazzer dependency is present the same {@link FuzzTargets} methods can be wired into
 * {@code @FuzzTest} entry points without change.
 */
class SeededFuzzTest {

    /** Deterministic seeds keep failures reproducible across machines and CI runs. */
    private static final long[] SEEDS = {1L, 42L, 0x5DEECE66DL, 0xBADF00DL};

    private static final int ITERATIONS_PER_SEED = 400;

    /** Corpus strings (kept small and varied) used as the base of mutated inputs. */
    private static final String[] CORPUS = {
            "{}", "[]", "null", "true", "false", "0", "-0", "1e309",
            "{\"a\":1}", "[1,2,3]", "\"hello\"",
            "{\"a\":[1,2,{\"b\":true}],\"c\":\"x\",\"d\":3.5,\"e\":null}",
            "[[[[[[[[[[1]]]]]]]]]]",
            "{\"é\":\"日本語\",\"emoji\":\"\uD83D\uDE00\"}",
            "{\"nested\":{\"deep\":{\"deeper\":[1,2,3]}}}",
            "18446744073709551615", "-9223372036854775808",
            "1.7976931348623157e308", "5e-324",
            "{\"k\":\"v\"}\n{\"k\":\"v2\"}\n",
            "1 2 3", "[1][2]", "{}{}",
            "{\"a\":1,\"b\":[true,false,null]}",
    };

    @Test
    void parserTargetNeverThrows() {
        forEachInput(FuzzTargets::parser);
    }

    @Test
    void paddedTargetNeverThrows() {
        forEachInput(FuzzTargets::padded);
    }

    @Test
    void onDemandTargetNeverThrows() {
        forEachInput(FuzzTargets::onDemand);
    }

    @Test
    void ndjsonTargetPassesAgree() {
        forEachInput(FuzzTargets::ndjson);
    }

    @Test
    void minifyTargetNeverThrows() {
        forEachInput(FuzzTargets::minify);
    }

    @Test
    void minifyImplTargetNeverGrows() {
        forEachInput(FuzzTargets::minifyImpl);
    }

    @Test
    void dumpTargetNeverThrows() {
        forEachInput(FuzzTargets::dump);
    }

    @Test
    void dumpRawTapeTargetNeverThrows() {
        forEachInput(FuzzTargets::dumpRawTape);
    }

    @Test
    void printJsonTargetNeverThrows() {
        forEachInput(FuzzTargets::printJson);
    }

    @Test
    void elementTargetNeverThrows() {
        forEachInput(FuzzTargets::element);
    }

    @Test
    void atPointerTargetNeverThrows() {
        forEachInput(FuzzTargets::atPointer);
    }

    @Test
    void atPathTargetNeverThrows() {
        forEachInput(FuzzTargets::atPath);
    }

    @Test
    void utf8TargetMatchesScalarReference() {
        forEachInput(FuzzTargets::utf8);
    }

    @Test
    void implementationsTargetNeverThrows() {
        forEachInput(FuzzTargets::implementations);
    }

    /** Runs {@code target} over every seed input; the target is expected to swallow errors. */
    private static void forEachInput(java.util.function.Consumer<byte[]> target) {
        for (long seed : SEEDS) {
            Random random = new Random(seed);
            // The provided corpus, verbatim.
            for (String s : CORPUS) {
                byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
                assertDoesNotThrow(() -> target.accept(bytes), () -> "corpus input: " + s);
            }
            // Mutated and random inputs.
            for (int i = 0; i < ITERATIONS_PER_SEED; i++) {
                byte[] input = randomInput(random);
                int index = i;
                assertDoesNotThrow(() -> target.accept(input),
                        () -> "random input (seed=" + seed + ", i=" + index + ")");
            }
        }
    }

    /** Builds a fuzz input: sometimes a mutated corpus string, sometimes pure random bytes. */
    private static byte[] randomInput(Random random) {
        if (random.nextBoolean()) {
            byte[] base = CORPUS[random.nextInt(CORPUS.length)].getBytes(StandardCharsets.UTF_8);
            byte[] mutated = base.clone();
            int flips = 1 + random.nextInt(4);
            for (int i = 0; i < flips && mutated.length > 0; i++) {
                mutated[random.nextInt(mutated.length)] = (byte) random.nextInt(256);
            }
            return mutated;
        }
        int len = random.nextInt(96);
        byte[] bytes = new byte[len];
        random.nextBytes(bytes);
        // Occasionally bias towards JSON structural bytes to reach deeper code paths.
        if (len > 0) {
            byte[] structural = {'{', '}', '[', ']', '"', '\\', ':', ',', '0', '9', '.', 'e', 'n', 't', 'f', ' '};
            for (int i = 0; i < len; i++) {
                if (random.nextInt(3) == 0) {
                    bytes[i] = structural[random.nextInt(structural.length)];
                }
            }
        }
        return bytes;
    }
}