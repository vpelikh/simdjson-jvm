package org.simdjson.benchmark.vector;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.ShortVector;


import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Vector API lane-width detection and selection.
 *
 * <p>The suite can compare 128-bit vs 256-bit lanes and reports which width the JVM selects.
 * The Java port uses
 * {@link ByteVector#SPECIES_PREFERRED} everywhere (see {@code Simd8}), which the JVM resolves to the
 * widest species the host supports without {@code -XX:UseAVX} style tuning. To compare widths, the
 * JVM must be launched with a different {@code -Djdk.incubator.vector.VECTOR_BITS} value; this
 * class reports which width is actually in effect and which widths the host could run.
 *
 * <p>{@link #report()} prints a one-line summary suitable for logging into benchmark runs (the
 * "auto-select" evidence), and {@link #preferredBits()} is the value scripts compare against the
 * requested width.
 */
public final class VectorWidth {

    private VectorWidth() {
        // utility class
    }

    /** The byte width (in bits) of the JVM's preferred byte species (128, 256, 512, ...). */
    public static int preferredBits() {
        return ByteVector.SPECIES_PREFERRED.vectorBitSize();
    }

    /** The byte width (in bits) of the JVM's preferred int species. */
    public static int preferredIntBits() {
        return IntVector.SPECIES_PREFERRED.vectorBitSize();
    }

    /** The byte width (in bits) of the JVM's preferred float species. */
    public static int preferredFloatBits() {
        return FloatVector.SPECIES_PREFERRED.vectorBitSize();
    }

    /** The byte width (in bits) of the JVM's preferred short species. */
    public static int preferredShortBits() {
        return ShortVector.SPECIES_PREFERRED.vectorBitSize();
    }

    /** The requested width from {@code -Djdk.incubator.vector.VECTOR_BITS}, or -1 if unset. */
    public static int requestedBits() {
        String value = System.getProperty("jdk.incubator.vector.VECTOR_BITS");
        if (value == null || value.isBlank()) {
            return -1;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Whether the host actually selected the width that was requested. */
    public static boolean matchesRequest() {
        int requested = requestedBits();
        return requested < 0 || requested == preferredBits();
    }

    /** A map of species name to the preferred bit width, for logging. */
    public static Map<String, Integer> speciesWidths() {
        Map<String, Integer> widths = new LinkedHashMap<>();
        widths.put("byte", preferredBits());
        widths.put("short", preferredShortBits());
        widths.put("int", preferredIntBits());
        widths.put("float", preferredFloatBits());
        return widths;
    }

    /** A human-readable one-line report of the effective vector width. */
    public static String report() {
        int requested = requestedBits();
        StringBuilder sb = new StringBuilder();
        sb.append("vector width: preferred=").append(preferredBits()).append(" bits");
        sb.append(" (byte=").append(preferredBits())
                .append(", short=").append(preferredShortBits())
                .append(", int=").append(preferredIntBits())
                .append(", float=").append(preferredFloatBits()).append(')');
        if (requested >= 0) {
            sb.append(", requested=").append(requested).append(" bits");
            if (!matchesRequest()) {
                sb.append(" [WARNING: host did not honour the requested width]");
            }
        } else {
            sb.append(", requested=auto (JVM default)");
        }
        return sb.toString();
    }

    /** Command-line entry point: prints {@link #report()}. */
    public static void main(String[] args) {
        System.out.println(report());
    }
}