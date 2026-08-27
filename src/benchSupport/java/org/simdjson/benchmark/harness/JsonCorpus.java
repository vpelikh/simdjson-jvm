package org.simdjson.benchmark.harness;

import java.nio.charset.StandardCharsets;
import java.util.Random;

/**
 * Deterministic synthetic corpus generators.
 *
 * <p>Port of the generators embedded in the C++ workloads:
 * <ul>
 *   <li>{@code benchmark/kostya/kostya.h} — {@code build_json_array(524288)}: a big array of
 *       coordinate objects with {@code x}/{@code y}/{@code z} doubles, a {@code name} string and a
 *       nested {@code opts} object.</li>
 *   <li>{@code benchmark/large_random/large_random.h} — {@code build_json_array(1000000)}: an array
 *       of {@code {"x":d,"y":d,"z":d}} objects.</li>
 *   <li>{@code benchmark/bench_stream_formats.cpp} — document streams of a fixed total byte size in
 *       NDJSON, RFC 7464 JSON-sequence, comma-delimited and single-array formats.</li>
 * </ul>
 *
 * <p>The C++ generators use {@code std::default_random_engine}, whose byte output is
 * implementation-defined, so this port generates structurally equivalent (not byte-identical) data
 * using a fixed-seed {@link Random}. That keeps the benchmark repeatable, which is what the timing
 * harness needs.
 */
public final class JsonCorpus {

    private JsonCorpus() {
        // utility class
    }

    /** Build the {@code kostya} workload: a large array of coordinate objects. */
    public static byte[] kostya(int count) {
        StringBuilder sb = new StringBuilder(count * 200);
        Random rng = new Random(42);
        sb.append("{\n    \"coordinates\": [\n");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(",\n");
            }
            appendCoordinate(rng, sb);
        }
        sb.append("\n    ],\n    \"info\": \"some info\"\n}\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendCoordinate(Random rng, StringBuilder sb) {
        sb.append("        {\n");
        sb.append("            \"x\": ").append(rng.nextDouble()).append(",\n");
        sb.append("            \"y\": ").append(rng.nextDouble()).append(",\n");
        sb.append("            \"z\": ").append(rng.nextDouble()).append(",\n");
        sb.append("            \"name\": \"");
        for (int i = 0; i < 6; i++) {
            sb.append((char) ('a' + rng.nextInt(26)));
        }
        sb.append(' ').append(rng.nextInt(10000)).append("\",\n");
        sb.append("            \"opts\": {\n");
        sb.append("                \"1\": [\n");
        sb.append("                    1,\n");
        sb.append("                    true\n");
        sb.append("                ]\n");
        sb.append("            }\n");
        sb.append("        }");
    }

    /** Build the {@code large_random} workload: an array of {@code {x,y,z}} objects. */
    public static byte[] largeRandom(int count) {
        StringBuilder sb = new StringBuilder(count * 60);
        Random rng = new Random(42);
        sb.append("[\n");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(",\n");
            }
            sb.append("{ \"x\":").append(rng.nextDouble())
                    .append(",  \"y\":").append(rng.nextDouble())
                    .append(", \"z\":").append(rng.nextDouble()).append('}');
        }
        sb.append("\n]\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Build a {@code numbers} array of doubles (used by the numbers-scan benchmarks). */
    public static byte[] numbers(int count) {
        StringBuilder sb = new StringBuilder(count * 12);
        Random rng = new Random(7);
        sb.append('[');
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(rng.nextDouble() * 1_000_000.0);
        }
        sb.append(']');
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Concatenate copies of an NDJSON file until it spans at least {@code targetBytes}, dropping the
     * header line from every copy (port of {@code large_amazon_cellphones.h build_json}).
     *
     * @param original the NDJSON file contents
     * @param targetBytes the target size (C++ uses 10 MB)
     * @return the expanded stream
     */
    public static byte[] repeatNdocuments(byte[] original, long targetBytes) {
        int firstLineEnd = 0;
        while (firstLineEnd < original.length && original[firstLineEnd] != '\n') {
            firstLineEnd++;
        }
        byte[] copy = java.util.Arrays.copyOfRange(original, Math.min(firstLineEnd + 1, original.length), original.length);
        int copies = 1;
        long size = original.length;
        while (size < targetBytes) {
            size += copy.length;
            copies++;
        }
        byte[] out = new byte[(int) Math.min(Integer.MAX_VALUE - 8, size)];
        int off = 0;
        System.arraycopy(original, 0, out, off, original.length);
        off += original.length;
        for (int i = 1; i < copies; i++) {
            System.arraycopy(copy, 0, out, off, copy.length);
            off += copy.length;
        }
        return off == out.length ? out : java.util.Arrays.copyOf(out, off);
    }

    /** A single stream document of the given payload size (port of {@code make_document}). */
    public static String streamDocument(long id, int payloadSize) {
        return "{\"id\":" + id + ",\"name\":\"aaaaaaaa\",\"payload\":\""
                + "x".repeat(payloadSize) + "\",\"flag\":true}";
    }

    /** The separator style of a synthetic document stream. */
    public enum StreamKind {
        /** Newline-delimited JSON. */
        NDJSON,
        /** RFC 7464 JSON text sequences (RS-delimited). */
        JSON_SEQUENCE,
        /** Comma-delimited documents (no surrounding array). */
        COMMA_DELIMITED,
        /** A single JSON array of comma-delimited documents. */
        COMMA_DELIMITED_ARRAY
    }

    /** A generated document stream and its document count. */
    public record Dataset(byte[] bytes, long count) {
    }

    /**
     * Build a document stream of roughly {@code targetBytes} bytes (port of {@code build_dataset}
     * in {@code bench_stream_formats.cpp}).
     *
     * @param kind the separator style
     * @param small whether documents use the small (16-byte) payload
     * @param targetBytes the approximate total size
     */
    public static Dataset streamDataset(StreamKind kind, boolean small, long targetBytes) {
        int payloadSize = small ? 16 : 4096;
        long count = targetBytes / (payloadSize + 48);
        StringBuilder sb = new StringBuilder((int) Math.min(Integer.MAX_VALUE - 8, count * (payloadSize + 64)));
        boolean rfc = kind == StreamKind.JSON_SEQUENCE;
        boolean comma = kind == StreamKind.COMMA_DELIMITED || kind == StreamKind.COMMA_DELIMITED_ARRAY;
        if (kind == StreamKind.COMMA_DELIMITED_ARRAY) {
            sb.append('[');
        }
        for (long i = 0; i < count; i++) {
            if (rfc) {
                sb.append('\u001e');
            }
            if (comma && i > 0) {
                sb.append(',');
            }
            sb.append(streamDocument(i, payloadSize));
            if (!comma) {
                sb.append('\n');
            }
        }
        if (kind == StreamKind.COMMA_DELIMITED_ARRAY) {
            sb.append(']');
        }
        return new Dataset(sb.toString().getBytes(StandardCharsets.UTF_8), count);
    }
}