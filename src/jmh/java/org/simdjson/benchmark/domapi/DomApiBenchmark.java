package org.simdjson.benchmark.domapi;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import org.simdjson.benchmark.harness.BenchmarkData;
import org.simdjson.dom.DomArray;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.ElementType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Port of {@code benchmark/bench_dom_api.cpp}: the DOM API surface benchmarks.
 *
 * <p>Covers the stable, portable subset of the C++ file: minify/serialize, prettify, the
 * string-builder serialization path, the numbers-array scans (including the pre-sized variant and
 * the {@code type()} variant), and the twitter {@code count}/default-profile/image-size
 * derivations. The C++ probes that reach into internals (exception-vs-error-code dispatch, custom
 * allocators) have no Java equivalent and are not ported.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class DomApiBenchmark {

    private byte[] twitterBytes;
    private byte[] numbersBytes;
    // Each parser owns one document; a single parser overwrites its document on every parse, so
    // the twitter and numbers roots need separate parsers to stay valid simultaneously.
    private DomParser twitterParser;
    private DomParser numbersParser;
    private DomElement twitter;
    private DomElement numbers;
    // Dedicated parse targets for the single-document benchmarks, so the parser is allocated once
    // outside the measured loop (matching the C++ parser.allocate()-before-loop pattern).
    private DomParser oneStringParser;
    private DomElement oneString;
    private DomParser bigStringParser;
    private DomElement bigString;
    private DomParser surrogateParser;
    private byte[] surrogateBytes;

    @Setup(Level.Trial)
    public void setup() {
        twitterBytes = BenchmarkData.loadBytes(BenchmarkData.TWITTER_JSON);
        numbersBytes = BenchmarkData.loadBytes(BenchmarkData.NUMBERS_JSON);
        twitterParser = new DomParser(twitterBytes.length + 1024);
        numbersParser = new DomParser(numbersBytes.length + 1024);
        twitter = twitterParser.parse(twitterBytes, twitterBytes.length);
        numbers = numbersParser.parse(numbersBytes, numbersBytes.length);

        byte[] oneStringBytes = "\"one string\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        oneStringParser = new DomParser(1024);
        oneString = oneStringParser.parse(oneStringBytes, oneStringBytes.length);

        StringBuilder content = new StringBuilder(100_002);
        content.append('"');
        for (int i = 0; i < 100_000; i++) {
            content.append((char) ('0' + i % 10));
        }
        content.append('"');
        byte[] bigStringBytes = content.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        bigStringParser = new DomParser(bigStringBytes.length + 64);
        bigString = bigStringParser.parse(bigStringBytes, bigStringBytes.length);

        surrogateBytes = "\"\\uD834\\uDD1E\\uD834\\uDD1E\\uD834\\uDD1E\\uD834\\uDD1E\\uD834\\uDD1E\\uD834\\uDD1E\\uD834\\uDD1E\\uD834\\uDD1E\\uD834\\uDD1E\\uD834\\uDD1E\""
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        surrogateParser = new DomParser(surrogateBytes.length + 64);
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        twitterParser.close();
        numbersParser.close();
        oneStringParser.close();
        bigStringParser.close();
        surrogateParser.close();
    }

    /** {@code serialize_twitter}: minify the twitter document (the C++ {@code simdjson::minify(doc)}). */
    @Benchmark
    public int minifyTwitter(Blackhole bh) {
        String minified = twitter.minify();
        bh.consume(minified);
        return minified.length();
    }

    /** {@code prettify_twitter}: pretty-print the twitter document. */
    @Benchmark
    public int prettifyTwitter(Blackhole bh) {
        String pretty = twitter.prettify();
        bh.consume(pretty);
        return pretty.length();
    }

    /** {@code numbers_scan}: read every number into a growing list. */
    @Benchmark
    public double numbersScan(Blackhole bh) {
        if (!numbers.isArray()) {
            throw new IllegalStateException("numbers.json is not an array");
        }
        List<Double> container = new ArrayList<>();
        double sum = 0;
        for (DomElement e : numbers.getArray()) {
            double x = e.getDouble();
            container.add(x);
            sum += x;
        }
        bh.consume(container);
        return sum;
    }

    /** {@code numbers_size_scan}: read every number into a pre-sized array. */
    @Benchmark
    public double numbersSizeScan(Blackhole bh) {
        DomArray arr = numbers.getArray();
        double[] container = new double[arr.size()];
        int pos = 0;
        double sum = 0;
        for (DomElement e : arr) {
            double x = e.getDouble();
            container[pos++] = x;
            sum += x;
        }
        if (pos != container.length) {
            throw new IllegalStateException("bad count");
        }
        bh.consume(container);
        return sum;
    }

    /** {@code numbers_type_scan}: check each element's {@code type()} before reading it. */
    @Benchmark
    public double numbersTypeScan(Blackhole bh) {
        DomArray arr = numbers.getArray();
        double sum = 0;
        for (DomElement e : arr) {
            if (e.type() != ElementType.DOUBLE) {
                throw new IllegalStateException("found a node that is not a number: " + e.type());
            }
            sum += e.getDouble();
        }
        bh.consume(sum);
        return sum;
    }

    /** {@code recover_one_string}: read a single string value from a small document. */
    @Benchmark
    public String recoverOneString(Blackhole bh) {
        String value = oneString.getString();
        bh.consume(value);
        return value;
    }

    /** {@code serialize_twitter}: serialize (compact) the twitter document. */
    @Benchmark
    public int serializeTwitter(Blackhole bh) {
        String serial = org.simdjson.dom.DomSerialization.serialize(twitter);
        bh.consume(serial);
        return serial.length();
    }

    /** {@code serialize_twitter_to_string}: serialize via {@code toJsonString()}. */
    @Benchmark
    public int serializeTwitterToString(Blackhole bh) {
        String serial = twitter.toJsonString();
        bh.consume(serial);
        return serial.length();
    }

    /** {@code serialize_big_string_to_string}: serialize a document that is one large string. */
    @Benchmark
    public int serializeBigStringToString(Blackhole bh) {
        String serial = bigString.toJsonString();
        bh.consume(serial);
        return serial.length();
    }

    /** {@code numbers_load_scan}: load numbers.json from disk each iteration and read it. */
    @Benchmark
    public double numbersLoadScan(Blackhole bh) {
        DomElement arr = numbersParser.parse(numbersBytes, numbersBytes.length);
        double sum = 0;
        for (DomElement e : arr.getArray()) {
            sum += e.getDouble();
        }
        bh.consume(sum);
        return sum;
    }

    /** {@code numbers_type_size_scan}: pre-sized array with a {@code type()} check per element. */
    @Benchmark
    public double numbersTypeSizeScan(Blackhole bh) {
        DomArray arr = numbers.getArray();
        double[] container = new double[arr.size()];
        int pos = 0;
        for (DomElement e : arr) {
            if (e.type() != ElementType.DOUBLE) {
                throw new IllegalStateException("found a node that is not a number: " + e.type());
            }
            container[pos++] = e.getDouble();
        }
        if (pos != container.length) {
            throw new IllegalStateException("bad count");
        }
        bh.consume(container);
        return container[0];
    }

    /** {@code parse_surrogate_pairs}: parse a document full of repeated surrogate-pair escapes. */
    @Benchmark
    public long parseSurrogatePairs(Blackhole bh) {
        DomElement doc = surrogateParser.parse(surrogateBytes, surrogateBytes.length);
        long length = doc.getString().length();
        bh.consume(length);
        return length;
    }

    /** {@code twitter_count}: {@code doc["search_metadata"]["count"]}. */
    @Benchmark
    public long twitterCount(Blackhole bh) {
        long count = twitter.getObject().atKey("search_metadata").getObject().atKey("count").getInt64();
        bh.consume(count);
        return count;
    }

    /** {@code twitter_default_profile}: count unique users with a default profile. */
    @Benchmark
    public int twitterDefaultProfile(Blackhole bh) {
        Set<String> defaultUsers = new HashSet<>();
        for (DomElement tweet : twitter.getObject().atKey("statuses").getArray()) {
            DomObject user = tweet.getObject().atKey("user").getObject();
            if (user.atKey("default_profile").getBool()) {
                defaultUsers.add(user.atKey("screen_name").getString());
            }
        }
        bh.consume(defaultUsers.size());
        return defaultUsers.size();
    }

    /** {@code twitter_image_sizes}: count unique image (w, h) sizes. */
    @Benchmark
    public int twitterImageSizes(Blackhole bh) {
        Set<Long> imageSizes = new HashSet<>();
        for (DomElement tweet : twitter.getObject().atKey("statuses").getArray()) {
            // The C++ code tolerates a missing "media" field (only some tweets have media).
            DomElement media;
            try {
                media = tweet.getObject().atKey("entities").getObject().atKey("media");
            } catch (org.simdjson.SimdjsonError e) {
                if (e.error() == org.simdjson.ErrorCode.NO_SUCH_FIELD) {
                    continue;
                }
                throw e;
            }
            if (!media.isArray()) {
                continue;
            }
            for (DomElement image : media.getArray()) {
                for (var size : image.getObject().atKey("sizes").getObject()) {
                    DomElement value = size.value();
                    long w = value.getObject().atKey("w").getInt64();
                    long h = value.getObject().atKey("h").getInt64();
                    imageSizes.add((w << 32) ^ h);
                }
            }
        }
        bh.consume(imageSizes.size());
        return imageSizes.size();
    }
}