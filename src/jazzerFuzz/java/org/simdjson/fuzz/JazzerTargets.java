package org.simdjson.fuzz;

import com.code_intelligence.jazzer.junit.FuzzTest;

/**
 * Jazzer (coverage-guided) entry points for the ported C++ fuzz targets.
 *
 * <p>These run only under the opt-in {@code jazzerFuzz} Gradle task and are the JVM analogue of
 * the C++ {@code LLVMFuzzerTestOneInput} entry points: each {@link FuzzTest} delegates to the
 * matching {@link FuzzTargets} method. Jazzer generates and grows its own corpus (cached under
 * {@code .cifuzz-corpus/} between runs) and can reach inputs a fixed corpus cannot; the
 * deterministic {@link SeededFuzzTest} remains the always-on CI path.
 *
 * <p>Each target is total: it must return normally on malformed input, so an unexpected exception
 * is a genuine finding (Jazzer reports it as a crash).
 */
class JazzerTargets {

    @FuzzTest(maxDuration = "15s")
    void domParser(byte[] data) {
        FuzzTargets.parser(data);
    }

    @FuzzTest(maxDuration = "15s")
    void onDemand(byte[] data) {
        FuzzTargets.onDemand(data);
    }

    @FuzzTest(maxDuration = "15s")
    void ndjson(byte[] data) {
        FuzzTargets.ndjson(data);
    }

    @FuzzTest(maxDuration = "15s")
    void minify(byte[] data) {
        FuzzTargets.minify(data);
    }

    @FuzzTest(maxDuration = "15s")
    void minifyImpl(byte[] data) {
        FuzzTargets.minifyImpl(data);
    }

    @FuzzTest(maxDuration = "15s")
    void dumpAndPrint(byte[] data) {
        FuzzTargets.dump(data);
        FuzzTargets.printJson(data);
        FuzzTargets.dumpRawTape(data);
    }

    @FuzzTest(maxDuration = "15s")
    void elementAccess(byte[] data) {
        FuzzTargets.element(data);
    }

    @FuzzTest(maxDuration = "15s")
    void pointerAndPath(byte[] data) {
        FuzzTargets.atPointer(data);
        FuzzTargets.atPath(data);
    }

    @FuzzTest(maxDuration = "15s")
    void utf8(byte[] data) {
        FuzzTargets.utf8(data);
    }

    @FuzzTest(maxDuration = "15s")
    void padded(byte[] data) {
        FuzzTargets.padded(data);
    }
}