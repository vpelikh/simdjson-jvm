package org.simdjson.benchmark;

import org.junit.jupiter.api.Test;
import org.simdjson.benchmark.benchfeatures.FeatureReport;
import org.simdjson.benchmark.harness.JsonStats;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the port of {@code benchmark/benchmarker.h json_stats} and the cost-analysis half of
 * {@code benchfeatures.cpp}.
 */
class JsonStatsTest {

    @Test
    void countsBlocksAndUtf8() {
        // One 64-byte block of ASCII plus a second block containing a non-ASCII byte.
        byte[] json = new byte[128];
        java.util.Arrays.fill(json, (byte) 'a');
        json[100] = (byte) 0x80; // triggers UTF-8 in block 1

        JsonStats stats = JsonStats.of(json, json.length, new long[]{0}, 1);
        assertEquals(2, stats.blocks());
        assertEquals(128, stats.bytes());
        assertEquals(1, stats.blocksWithUtf8(), "only the second block has UTF-8");
        assertEquals(1, stats.blocksWithUtf8Flipped(), "the UTF-8 predicate flips once");
        // The single structural index passed in is the sentinel at offset 0, so block 0 counts as
        // having one structural and block 1 as having none.
        assertEquals(0, stats.structurals(), "nStructuralIndexes - 1 == 0");
        assertEquals(1, stats.blocksWith0Structurals(), "only block 1 has no structurals");
        assertEquals(1, stats.blocksWith1Structural(), "only block 0 has a structural");
    }

    @Test
    void countsEscapesAndFlips() {
        byte[] json = new byte[128];
        java.util.Arrays.fill(json, (byte) 'a');
        json[10] = '\\'; // escape in block 0 only

        JsonStats stats = JsonStats.of(json, json.length, new long[]{0}, 1);
        assertEquals(1, stats.blocksWithEscapes());
        assertEquals(1, stats.blocksWithEscapesFlipped());
    }

    @Test
    void countsStructuralDensity() {
        // Two blocks; 10 structural positions in block 0, 1 in block 1 -> 8+ only in block 0.
        byte[] json = new byte[128];
        java.util.Arrays.fill(json, (byte) 'a');
        long[] indexes = new long[12];
        indexes[0] = 0; // sentinel
        for (int i = 1; i <= 10; i++) {
            indexes[i] = i;
        }
        indexes[11] = 70;
        JsonStats stats = JsonStats.of(json, json.length, indexes, indexes.length);
        assertEquals(11, stats.structurals(), "nStructuralIndexes - 1");
        // Both blocks have at least one structural (10 in block 0, the index at 70 in block 1), so
        // the 0-structural and 1+-structural predicates never become true/false consistently.
        assertEquals(0, stats.blocksWith0Structurals(), "both blocks have structurals");
        assertEquals(2, stats.blocksWith1Structural(), "both blocks have at least one");
        assertEquals(1, stats.blocksWith8Structurals(), "only block 0 reaches 8");
        assertEquals(0, stats.blocksWith16Structurals());
        assertEquals(0, stats.blocksWith1StructuralFlipped(), "1+-structural never flips");
        assertEquals(1, stats.blocksWith8StructuralsFlipped(), "8+-structural flips once");
    }

    @Test
    void summaryMentionsAllFeatures() {
        byte[] json = new byte[64];
        java.util.Arrays.fill(json, (byte) 'a');
        String summary = JsonStats.of(json, json.length, new long[]{0}, 1).summary();
        assertTrue(summary.contains("utf8="));
        assertTrue(summary.contains("escapes="));
        assertTrue(summary.contains("16+-struct="));
    }

    @Test
    void costPerBlockIsMarginal() {
        // present=20 ns/block, base=10 ns/block, 5 feature blocks -> 2 ns per feature block.
        assertEquals(2.0, FeatureReport.costPerBlock(20.0, 10.0, 5));
        assertEquals(0.0, FeatureReport.costPerBlock(20.0, 10.0, 0));
    }

    @Test
    void calcExpectedAddsFeatureCosts() {
        JsonStats target = new JsonStats(128, 2, 0,
                1, 0, 1, 0,
                1, 0, 1, 0,
                0, 0, 0, 0);
        // Base 10 ns/block * 2 blocks = 20; utf-8 1 block * 3 = 3; escape 1 block * 4 = 4.
        double predicted = FeatureReport.calcExpected(target, 10.0,
                Map.of("utf-8", 3.0, "escape", 4.0));
        assertEquals(27.0, predicted, 1e-9);
    }

    @Test
    void reportRendersAllFeatures() {
        byte[] json = new byte[64];
        java.util.Arrays.fill(json, (byte) 'a');
        JsonStats target = JsonStats.of(json, json.length, new long[]{0}, 1);
        String report = FeatureReport.report(10.0,
                Map.of("utf-8", 12.0, "escape", 11.0),
                Map.of("utf-8", 1L, "escape", 1L),
                target, 100.0);
        assertTrue(report.contains("base:"));
        assertTrue(report.contains("utf-8"));
        assertTrue(report.contains("target:"));
    }
}