package org.simdjson.internal;

import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Detects the host CPU architecture so the SIMD stage-1 kernels can dispatch to the correct
 * C++-ported {@code json_character_block::classify}.
 *
 * <p>In C++ upstream, each SIMD implementation supplies its own {@code classify} (the arm64
 * kernel recognises a trailing {@code 0xFF} byte as an operator; the westmere/{@code haswell}
 * kernel instead folds form-feed {@code 0x0C} and {@code SUB 0x1A} into operators via the
 * {@code | 0x20} trick). This detector mirrors that runtime selection: the JVM {@code os.arch}
 * property determines which kernel the {@code vector} backend uses.
 *
 * <p>The probe is pluggable (see {@link #withOverride(BooleanSupplier)}), so tests can
 * exercise both the arm64 and x86 paths deterministically regardless of the host.
 */
public final class SimdArchitecture {

    /** Whether the current host is a 64-bit ARM (aarch64/arm64). */
    private static volatile BooleanSupplier arm64Probe = SimdArchitecture::detectArm64FromSystem;

    /**
     * The resolved architecture flag. {@link #isArm64()} is on the stage-1 hot path (once per
     * classify chunk), so it reads this field instead of re-querying {@code os.arch} through the
     * probe every call. Kept in sync by {@link #withOverride} / {@link #restoreDefault}.
     */
    private static volatile boolean arm64 = detectArm64FromSystem();

    private SimdArchitecture() {
        // no instantiation
    }

    /**
     * Detect the current target architecture.
     *
     * @return {@code true} for 64-bit ARM, {@code false} for x86/x64 (the westmere/haswell path)
     */
    public static boolean isArm64() {
        return arm64;
    }

    /**
     * Install a custom arm64 probe. Primarily for tests to force either the arm64 or the
     * x86 (westmere/haswell) classify path.
     *
     * @param probe the new probe; must not be null
     */
    public static void withOverride(BooleanSupplier probe) {
        arm64Probe = Objects.requireNonNull(probe, "probe");
        arm64 = arm64Probe.getAsBoolean();
    }

    /**
     * Restore the default system-property-based probe.
     */
    public static void restoreDefault() {
        arm64Probe = SimdArchitecture::detectArm64FromSystem;
        arm64 = detectArm64FromSystem();
    }

    private static boolean detectArm64FromSystem() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return arch.equals("aarch64") || arch.equals("arm64");
    }
}