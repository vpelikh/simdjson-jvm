package org.simdjson.benchmark.benchfeatures;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Generator for the {@code benchfeatures} corpus.
 *
 * <p>Port of {@code jsonexamples/generated/genfeaturejson.rb} (simdjson-data). The C++ feature
 * analysis in {@code benchmark/benchfeatures.cpp} parses these files to attribute stage-1 cost to
 * individual block features (UTF-8, escapes, structural density, branch misses). Each file is
 * 640 KB of 64-byte chunks, each chunk crafted so exactly one block feature is exercised.
 *
 * <p>The Ruby {@code prepare_chunk} pads a payload to 63 bytes and appends a newline (or a space
 * for the {@code -full} variants, which must contain no newlines at all).
 *
 * <p>The upstream {@code -miss} variants interleave two repeating chunks according to templates in
 * {@code generated/miss-templates/{64,128}.txt}. Those templates are not part of this repository, so
 * {@link #build} produces the miss variant by deterministic alternation of the two repeats, which
 * exercises the same "feature flips between blocks" behaviour (its absolute miss rate differs, so
 * the analysis treats it as a relative measurement).
 */
public final class FeatureJsonGenerator {

    /** Ruby {@code file_size = 640 * 1000}. */
    public static final int FILE_SIZE = 640 * 1000;

    /** The block size the feature files are tuned for. */
    public static final int BLOCK_SIZE = 64;

    private FeatureJsonGenerator() {
        // utility class
    }

    /** The three generated variants of one feature file. */
    public record Files(byte[] full, byte[] half, byte[] miss) {
    }

    /** One feature file family, mirroring one {@code write_files} call. */
    public record Family(String name, String start, String repeat, String end, String repeat2) {

        public Files generate() {
            return build(start, repeat, end, repeat2);
        }

        public String fullName() {
            return name + "-full.json";
        }

        public String fileName() {
            return name + ".json";
        }

        public String missName() {
            return name + "-miss.json";
        }
    }

    /** Build the file variants for one feature. */
    public static Files build(String start, String repeat, String end, String repeat2) {
        byte[] start1 = chunk(start, true);
        byte[] repeat1 = chunk(repeat, true);
        byte[] end1 = chunk(end, true);

        byte[] full = writeFull(chunk(start, false), chunk(repeat, false), chunk(end, false));

        byte[] alt = chunk(repeat2, true);
        byte[] half = writeHalf(start1, repeat1, end1, alt);
        byte[] miss = writeHalfMiss(start1, repeat1, end1, alt);
        return new Files(full, half, miss);
    }

    /** Pad a payload to a 64-byte chunk (port of {@code prepare_chunk}). */
    private static byte[] chunk(String payload, boolean newline) {
        String s = payload;
        int pad = BLOCK_SIZE - s.getBytes(StandardCharsets.UTF_8).length - 1;
        String out = s + " ".repeat(Math.max(0, pad)) + (newline ? '\n' : ' ');
        return out.getBytes(StandardCharsets.UTF_8);
    }

    /** Port of {@code write_full}: start + repeats of repeat1, ending with end1, exactly fileSize. */
    private static byte[] writeFull(byte[] start1, byte[] repeat1, byte[] end1) {
        byte[] out = new byte[FILE_SIZE];
        int pos = copy(out, 0, start1);
        if (repeat1.length == 0) {
            return out; // only "0-structurals" has an empty repeat, and it is handled by writeHalf.
        }
        int repeatEnd = FILE_SIZE - end1.length;
        while (pos < repeatEnd) {
            pos = copy(out, pos, repeat1);
        }
        copy(out, pos, end1);
        return out;
    }

    /** Port of {@code write_half}. */
    private static byte[] writeHalf(byte[] start1, byte[] repeat1, byte[] end1, byte[] alt) {
        byte[] out = new byte[FILE_SIZE];
        byte[] repeat2 = alt.length == 0 ? new byte[0] : repeatTo(alt, repeat1.length);
        int pos = copy(out, 0, start1);
        // First half: repeat1 until the halfway point, closing with repeat2.
        int halfway = start1.length + (FILE_SIZE / 2 - start1.length - end1.length) + repeat2.length;
        if (repeat2.length > 0 && repeat2.length <= halfway) {
            while (pos < halfway - repeat2.length) {
                pos = copy(out, pos, repeat1);
            }
            pos = copy(out, pos, repeat2);
            // Second half: repeat2 until the end, then end1.
            while (pos < FILE_SIZE - end1.length) {
                pos = copy(out, pos, repeat2);
            }
        } else {
            // No alternate (e.g. 0-structurals has an empty repeat2): fill with the empty chunk.
            while (pos < FILE_SIZE - end1.length) {
                pos = copy(out, pos, repeat1);
            }
        }
        copy(out, FILE_SIZE - end1.length, end1);
        return out;
    }

    /**
     * The {@code -miss} variant: alternate {@code repeat1} and {@code repeat2} every chunk so the
     * stage-1 feature-specific branch flips between blocks.
     */
    private static byte[] writeHalfMiss(byte[] start1, byte[] repeat1, byte[] end1, byte[] alt) {
        byte[] out = new byte[FILE_SIZE];
        byte[] repeat2 = alt.length == 0 ? new byte[0] : repeatTo(alt, repeat1.length);
        int pos = copy(out, 0, start1);
        int limit = FILE_SIZE - end1.length;
        if (repeat2.length == 0 || repeat2.length != repeat1.length) {
            while (pos < limit) {
                pos = copy(out, pos, repeat1);
            }
        } else {
            boolean first = true;
            while (pos < limit) {
                pos = copy(out, pos, first ? repeat1 : repeat2);
                first = !first;
            }
        }
        copy(out, FILE_SIZE - end1.length, end1);
        return out;
    }

    /** Tile {@code unit} to exactly {@code length} bytes (the Ruby {@code repeat2 * n}). */
    private static byte[] repeatTo(byte[] unit, int length) {
        if (unit.length == 0 || length < unit.length) {
            return unit;
        }
        byte[] out = new byte[length - (length % unit.length)];
        for (int i = 0; i < out.length; i += unit.length) {
            System.arraycopy(unit, 0, out, i, unit.length);
        }
        return out;
    }

    private static int copy(byte[] out, int pos, byte[] src) {
        if (src.length == 0) {
            return pos;
        }
        int n = Math.min(src.length, out.length - pos);
        if (n > 0) {
            System.arraycopy(src, 0, out, pos, n);
        }
        return pos + n;
    }

    /** The feature families from the upstream script. */
    public static List<Family> all() {
        List<Family> families = new ArrayList<>();
        families.add(new Family("utf-8",
                "[\"\u058f\",\"\u058f\",{}", ",\"\u058f\",\"\u058f\",{}", ",\"\u058f\",\"\u058f\",\"\u058f\"]",
                ",\"ab\",\"ab\",{}"));
        families.add(new Family("escape",
                "[\"\\\"\",\"\\\"\",{}", ",\"\\\"\",\"\\\"\",{}", ",\"\\\"\",\"\\\"\",\"\\\"\"]",
                ",\"ab\",\"ab\",{}"));
        families.add(new Family("0-structurals", "\"ab\"", "", "", ""));
        families.add(new Family("7-structurals",
                "[\"ab\",\"ab\",{}", ",\"ab\",\"ab\",{}", ",\"ab\",\"ab\",\"ab\"]", ""));
        families.add(new Family("15-structurals",
                "[\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",{}",
                ",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",{}",
                ",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\"]", ""));
        families.add(new Family("23-structurals",
                "[\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",{}",
                ",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",{}",
                ",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\",\"ab\"]", ""));
        return families;
    }
}