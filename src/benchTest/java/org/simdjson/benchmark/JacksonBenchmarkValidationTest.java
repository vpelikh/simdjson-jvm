package org.simdjson.benchmark;

import org.junit.jupiter.api.Test;
import org.simdjson.benchmark.thirdparty.JacksonMaterializeBenchmark;
import org.simdjson.benchmark.thirdparty.JacksonParseBenchmark;
import org.simdjson.benchmark.thirdparty.JacksonTopTweetBenchmark;
import org.simdjson.benchmark.workload.TopTweetBenchmark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates the third-party (Jackson) benchmarks through their public interfaces.
 *
 * <p>The JMH harness already validates every non-reference implementation in {@code setup()}
 * (a fast-but-wrong arm aborts the run); these tests make the same guarantee outside a JMH
 * fork: they drive each implementation method directly and assert that simdjson-jvm and Jackson
 * agree on the exact results, so a disagreement fails {@code ./gradlew benchTest} quickly instead
 * of surfacing during a long benchmark sweep.
 */
class JacksonBenchmarkValidationTest {

    /** twitter.json + citm_catalog.json exercise arrays, deep objects, unicode and numerics. */
    private static final String[] PARSE_FILES = {
            "twitter.json", "citm_catalog.json"
    };

    @Test
    void allParseImplementationsCountTheSameScalars() {
        for (String file : PARSE_FILES) {
            JacksonParseBenchmark benchmark = new JacksonParseBenchmark();
            benchmark.impl = "simdjson_dom";
            benchmark.file = file;
            benchmark.setup();
            try {
                long dom = benchmark.countSimdjsonDom();
                assertTrue(dom > 0, file + ": the DOM reference counted no scalars");
                assertEquals(dom, benchmark.countSimdjsonOnDemand(),
                        file + ": on-demand disagrees with the DOM scalar count");
                assertEquals(dom, benchmark.countJacksonTree(),
                        file + ": jackson readTree disagrees with the DOM scalar count");
                assertEquals(dom, benchmark.countJacksonStream(),
                        file + ": jackson streaming disagrees with the DOM scalar count");
            } finally {
                benchmark.tearDown();
            }
        }
    }

    @Test
    void setupValidatesNonReferenceParsers() {
        // Each implementation's trial setup compares itself against the DOM reference; a wrong
        // count must throw before any timing. Driving setup() per arm exercises that path.
        for (String impl : new String[]{"simdjson_dom", "simdjson_ondemand",
                "jackson_tree", "jackson_stream"}) {
            JacksonParseBenchmark benchmark = new JacksonParseBenchmark();
            benchmark.impl = impl;
            benchmark.file = "twitter.json";
            try {
                benchmark.setup();
            } finally {
                benchmark.tearDown();
            }
        }
    }

    @Test
    void topTweetAllFourImplementationsAgree() {
        JacksonTopTweetBenchmark benchmark = new JacksonTopTweetBenchmark();
        benchmark.impl = "dom";
        benchmark.setup();
        try {
            TopTweetBenchmark.TopTweet dom = benchmark.runDom();
            TopTweetBenchmark.TopTweet onDemand = benchmark.runOnDemand();
            TopTweetBenchmark.TopTweet tree = benchmark.runJacksonTree();
            TopTweetBenchmark.TopTweet pojo = benchmark.runJacksonPojo();

            // The workload must have found something, and all four arms must agree exactly.
            assertTrue(dom.retweetCount() >= 0 && dom.retweetCount() <= 60,
                    "retweet count outside the threshold window: " + dom);
            assertFalse(dom.text().isEmpty(), "the winning tweet must have text");
            assertEquals(dom, onDemand, "on-demand must find the same top tweet as DOM");
            assertEquals(dom, tree, "jackson tree navigation must find the same top tweet");
            assertEquals(dom, pojo, "jackson data binding must find the same top tweet");
            // run() dispatches by @Param impl; make sure the wiring resolves too.
            assertEquals(dom, benchmark.run(), "dispatched run() must match the reference");
        } finally {
            benchmark.tearDown();
        }
    }

    @Test
    void topTweetSetupValidatesNonReferenceArms() {
        for (String impl : new String[]{"dom", "ondemand", "jackson_tree", "jackson_pojo"}) {
            JacksonTopTweetBenchmark benchmark = new JacksonTopTweetBenchmark();
            benchmark.impl = impl;
            try {
                benchmark.setup();
            } finally {
                benchmark.tearDown();
            }
        }
    }

    /** All four corpus roots: objects for twitter/citm/gsoc, an array for numbers. */
    private static final String[] MATERIALIZE_FILES = {
            "twitter.json", "citm_catalog.json", "gsoc-2018.json", "numbers.json"
    };

    @Test
    void materializationSeesTheSameRootArityAcrossLibraries() {
        for (String file : MATERIALIZE_FILES) {
            JacksonMaterializeBenchmark dom = new JacksonMaterializeBenchmark();
            dom.impl = "simdjson_dom";
            dom.file = file;
            dom.setup();
            JacksonMaterializeBenchmark tree = new JacksonMaterializeBenchmark();
            tree.impl = "jackson_tree"; // setup() diffs this arm against the DOM reference itself
            tree.file = file;
            try {
                tree.setup();
                long domArity = dom.measureSimdjsonDom();
                assertTrue(domArity > 0, file + ": root arity must be observable");
                assertEquals(domArity, tree.measureJacksonTree(),
                        file + ": jackson readTree disagrees with the DOM root arity");
            } finally {
                dom.tearDown();
                tree.tearDown();
            }
        }
    }
}
