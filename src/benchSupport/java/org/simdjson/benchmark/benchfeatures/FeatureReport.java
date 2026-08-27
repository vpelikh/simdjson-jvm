package org.simdjson.benchmark.benchfeatures;

import org.simdjson.benchmark.harness.JsonStats;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Port of the cost-analysis half of {@code benchmark/benchfeatures.cpp}.
 *
 * <p>The C++ tool computes, for each stage, the marginal per-block cost of a block feature by
 * subtracting the measured ns/block of a "feature present" file from the ns/block of a "feature
 * absent" base file, and normalising by the number of blocks that carry the feature:
 *
 * <pre>
 *   cost_per_block(feature, base) = (feature[stage] - base[stage]) / feature_stats.feature_blocks
 * </pre>
 *
 * <p>It then multiplies those per-block costs by the feature's block counts in a real corpus file to
 * <em>predict</em> that file's cost, and compares the prediction with the measured cost. This class
 * performs that arithmetic, given the measured through-puts and the {@link JsonStats} of each file.
 *
 * <p>The C++ tool additionally reads hardware branch-miss counters to refine the prediction; JMH has
 * no portable counter access, so the miss-adjusted columns of the C++ output are not reproduced.
 */
public final class FeatureReport {

    private FeatureReport() {
        // utility class
    }

    /** The measured cost of one feature file, in nanoseconds per block. */
    public record StageCost(double nsPerBlock) {
    }

    /**
     * Marginal per-block cost of a "present" feature relative to a "base" file (port of
     * {@code cost_per_block}).
     *
     * @param presentNsPerBlock ns/block of the file that has the feature
     * @param baseNsPerBlock ns/block of the file without the feature
     * @param featureBlocks the number of blocks in {@code present} that carry the feature
     */
    public static double costPerBlock(double presentNsPerBlock, double baseNsPerBlock, long featureBlocks) {
        if (featureBlocks == 0) {
            return 0;
        }
        return (presentNsPerBlock - baseNsPerBlock) / featureBlocks;
    }

    /** ns/block of one measurement (the C++ {@code best.elapsed_ns() / stats->blocks}). */
    public static double nsPerBlock(double nsPerIteration, JsonStats stats) {
        return stats.blocks() == 0 ? 0 : nsPerIteration / stats.blocks();
    }

    /**
     * Predict a file's total cost (ns) from the per-block costs of each feature and the file's own
     * block counts (port of {@code calc_expected}).
     *
     * @param baseCostPerBlock the cost of a block with no feature
     * @param stats the target file's block statistics
     * @param perBlockCosts the marginal per-block cost keyed by feature name
     * @return the predicted total cost in ns
     */
    public static double calcExpected(JsonStats stats, double baseCostPerBlock,
                                      Map<String, Double> perBlockCosts) {
        double expected = stats.blocks() * baseCostPerBlock;
        expected += featureCount("0-structurals", stats) * perBlockCosts.getOrDefault("0-structurals", 0.0);
        expected += featureCount("1-structurals", stats) * perBlockCosts.getOrDefault("1-structurals", 0.0);
        expected += featureCount("8-structurals", stats) * perBlockCosts.getOrDefault("8-structurals", 0.0);
        expected += featureCount("16-structurals", stats) * perBlockCosts.getOrDefault("16-structurals", 0.0);
        expected += stats.blocksWithUtf8() * perBlockCosts.getOrDefault("utf-8", 0.0);
        expected += stats.blocksWithEscapes() * perBlockCosts.getOrDefault("escape", 0.0);
        return expected;
    }

    private static long featureCount(String feature, JsonStats stats) {
        return switch (feature) {
            case "0-structurals" -> stats.blocksWith0Structurals();
            case "1-structurals" -> stats.blocksWith1Structural();
            case "8-structurals" -> stats.blocksWith8Structurals();
            case "16-structurals" -> stats.blocksWith16Structurals();
            default -> 0;
        };
    }

    /**
     * Build the column set the C++ tool prints: each feature's per-block cost, plus the prediction
     * error against the measured cost.
     *
     * @param baseNsPerBlock the empty/base file's ns per block
     * @param presentNsPerBlock ns per block keyed by feature name
     * @param featureBlockCounts the feature block counts keyed by feature name
     * @param target the file to predict
     * @param targetMeasuredNs the measured total cost of {@code target}
     * @return a rendered report
     */
    public static String report(double baseNsPerBlock,
                                Map<String, Double> presentNsPerBlock,
                                Map<String, Long> featureBlockCounts,
                                JsonStats target,
                                double targetMeasuredNs) {
        Map<String, Double> costs = new LinkedHashMap<>();
        presentNsPerBlock.forEach((feature, ns) ->
                costs.put(feature, costPerBlock(ns, baseNsPerBlock, featureBlockCounts.getOrDefault(feature, 0L))));

        double predicted = calcExpected(target, baseNsPerBlock, costs);
        double delta = targetMeasuredNs - predicted;

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("base: %.4f ns/block%n", baseNsPerBlock));
        costs.forEach((feature, cost) ->
                sb.append(String.format("  %-16s %+10.4f ns/block%n", feature, cost)));
        sb.append(String.format("target: blocks=%d measured=%.2f ns predicted=%.2f ns delta=%+.2f ns%n",
                target.blocks(), targetMeasuredNs, predicted, delta));
        return sb.toString();
    }
}