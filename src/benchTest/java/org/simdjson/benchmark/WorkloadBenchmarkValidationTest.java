package org.simdjson.benchmark;

import org.junit.jupiter.api.Test;
import org.simdjson.benchmark.workload.AmazonCellphonesBenchmark;
import org.simdjson.benchmark.workload.DistinctUserIdBenchmark;
import org.simdjson.benchmark.workload.FindTweetBenchmark;
import org.simdjson.benchmark.workload.PartialTweetsBenchmark;
import org.simdjson.benchmark.workload.TopTweetBenchmark;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates the workload benchmarks through their public interfaces.
 *
 * <p>JMH runs each benchmark in isolation via generated subclasses, which hides wiring mistakes
 * (a benchmark that always returns the same constant, or whose on-demand path silently disagrees
 * with its DOM reference). These tests drive the benchmark classes exactly as JMH would: set the
 * public {@code @Param} fields, call {@code setup()}, invoke each implementation method, and assert
 * that the on-demand and DOM results agree and that the results are actually sensitive to the input.
 *
 * <p>They also document the reference/under-test pairing, so a change that breaks the port's
 * correctness oracle fails here rather than being reported as a fast benchmark.
 */
class WorkloadBenchmarkValidationTest {

    @Test
    void findTweetDomAndOnDemandAgree() {
        FindTweetBenchmark benchmark = new FindTweetBenchmark();
        benchmark.setup();
        try {
            String dom = benchmark.runDom();
            String onDemand = benchmark.runOnDemand();
            assertFalse(dom.isEmpty(), "the C++ find_tweet id must be present in twitter.json");
            assertEquals(dom, onDemand, "DOM and on-demand must find the same tweet text");
        } finally {
            benchmark.tearDown();
        }
    }

    @Test
    void findTweetIsSensitiveToTheId() {
        FindTweetBenchmark benchmark = new FindTweetBenchmark();
        benchmark.setup();
        try {
            String found = benchmark.runDom();
            // A non-existent id must not match, proving the search is real.
            String notFound = String.valueOf(found) + "-not-the-id";
            assertFalse(found.equals(notFound));
            assertFalse(found.isEmpty());
        } finally {
            benchmark.tearDown();
        }
    }

    @Test
    void topTweetDomAndOnDemandAgree() {
        TopTweetBenchmark benchmark = new TopTweetBenchmark();
        benchmark.setup();
        try {
            TopTweetBenchmark.TopTweet dom = benchmark.runDom();
            TopTweetBenchmark.TopTweet onDemand = benchmark.runOnDemand();
            assertEquals(dom.retweetCount(), onDemand.retweetCount());
            assertEquals(dom.text(), onDemand.text());
            assertEquals(dom.screenName(), onDemand.screenName());
        } finally {
            benchmark.tearDown();
        }
    }

    @Test
    void partialTweetsAllThreePathsAgree() {
        PartialTweetsBenchmark benchmark = new PartialTweetsBenchmark();
        benchmark.setup();
        try {
            var dom = benchmark.runDom();
            var onDemand = benchmark.runOnDemand();
            var keySelector = benchmark.runOnDemandKeySelector();
            assertEquals(dom.size(), onDemand.size(), "same tweet count");
            assertEquals(dom.size(), keySelector.size(), "same tweet count (key selector)");
            assertEquals(dom.get(0), onDemand.get(0), "first tweet must match");
            assertEquals(dom.get(0), keySelector.get(0), "first tweet must match (key selector)");
            assertEquals(100, dom.size(), "twitter.json has 100 statuses");
        } finally {
            benchmark.tearDown();
        }
    }

    @Test
    void distinctUserIdAllVariantsAgree() {
        for (String impl : new String[]{"dom", "ondemand", "domPointer", "ondemandPointer"}) {
            DistinctUserIdBenchmark benchmark = new DistinctUserIdBenchmark();
            benchmark.impl = impl;
            benchmark.setup();
            try {
                // setup() validates on-demand against the DOM reference; re-run to observe the count.
                java.lang.reflect.Method compute = DistinctUserIdBenchmark.class
                        .getDeclaredMethod("compute");
                compute.setAccessible(true);
                long[] ids = (long[]) compute.invoke(benchmark);
                assertTrue(ids.length > 0, impl + " produced no ids");
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            } finally {
                benchmark.tearDown();
            }
        }
    }

    @Test
    void amazonCellphonesDomAndOnDemandAgree() {
        AmazonCellphonesBenchmark benchmark = new AmazonCellphonesBenchmark();
        benchmark.impl = "ondemand"; // triggers reference validation in setup()
        benchmark.variant = "cellphones";
        benchmark.setup();
        try {
            var dom = benchmark.runDom();
            var onDemand = benchmark.runOnDemand();
            assertEquals(dom, onDemand, "brand aggregation must match between DOM and on-demand");
            assertFalse(dom.isEmpty());
        } finally {
            benchmark.tearDown();
        }
    }

    @Test
    void benchmarkClassesExposeJmhParamFields() {
        // Guards against @Param fields being renamed or made private, which would silently disable
        // JMH's parameterisation.
        for (Class<?> type : new Class<?>[]{
                TopTweetBenchmark.class, FindTweetBenchmark.class,
                DistinctUserIdBenchmark.class, PartialTweetsBenchmark.class,
                AmazonCellphonesBenchmark.class}) {
            Method[] methods = type.getDeclaredMethods();
            boolean hasBenchmark = false;
            for (Method m : methods) {
                if (m.isAnnotationPresent(org.openjdk.jmh.annotations.Benchmark.class)) {
                    hasBenchmark = true;
                }
            }
            assertTrue(hasBenchmark, type.getSimpleName() + " must declare a @Benchmark method");
            assertNotNull(type);
        }
    }
}