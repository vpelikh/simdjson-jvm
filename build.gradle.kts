import java.net.URI
import org.gradle.process.ExecOperations

interface InjectedExecOps {
    @get:javax.inject.Inject
    val execOps: ExecOperations
}

plugins {
    id("java-library")
    id("me.champeau.jmh") version "0.7.4"
    id("com.vanniktech.maven.publish") version "0.37.0"
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

// Jackson for the third-party comparison benchmarks (src/jmh .../thirdparty/): the Jackson 3
// line (tools.jackson.* group/artifacts), pinned to the current Maven Central release.
// Bump deliberately together with a re-run of `./gradlew benchTest` and the Jackson* benchmarks.
val jacksonVersion = "3.3.0"

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.2")
}

// ---------------------------------------------------------------------------
// incubator.vector / module-path configuration
// ---------------------------------------------------------------------------
// The Vector API (jdk.incubator.vector) is a JDK module that is present in every
// supported JDK, so --add-modules is always passed to the compiler and the test JVM
// (the sources import the incubator API directly). The "with and without the
// incubator.vector module" axis the issue asks for is the module-path vs classpath
// configuration: by default the build compiles and tests against module-info.java
// (module path), and CI additionally runs -Pjava.modularity.inferModulePath=false,
// which makes Gradle ignore module-info.java and run everything on the classpath
// (the plain-library-consumer setup).
tasks.compileJava {
    options.compilerArgs.addAll(listOf("--add-modules=jdk.incubator.vector"))
}

tasks.compileTestJava {
    options.compilerArgs.addAll(listOf("--add-modules=jdk.incubator.vector"))
}

tasks.test {
    jvmArgs("--add-modules=jdk.incubator.vector")
    // Allow forcing the Vector API lane width to exercise the 256/512-bit code paths:
    //   ./gradlew test -Pvector.bits=512
    (project.findProperty("vector.bits") as String?)?.let {
        jvmArgs("-Djdk.incubator.vector.VECTOR_BITS=$it")
    }
    // Select the stage-2 walk implementation: recursive (default) or flat (the C++ goto state
    // machine). Used to A/B the two on a wide host: ./gradlew test -Pstage2.walk=flat
    (project.findProperty("stage2.walk") as String?)?.let {
        jvmArgs("-Dsimdjson.stage2.walk=$it")
    }
    useJUnitPlatform()
}

// ---------------------------------------------------------------------------
// Maven Central publishing (io.github.vpelikh:simdjson-jvm)
// ---------------------------------------------------------------------------
// Version model: gradle.properties holds the next development version as a -SNAPSHOT.
// * Every push to main publishes that -SNAPSHOT to the Central snapshots repository
//   (task publishAllPublicationsToMavenCentralRepository, see publish.yml).
// * The release workflow publishes an explicit version (-Pversion=x.y.z), tags it and
//   bumps gradle.properties to the next patch -SNAPSHOT.
group = "io.github.vpelikh"

// The published javadoc jar must not depend on doclint strictness (a stray @param typo
// would otherwise fail the release); warnings are kept in the build log.
tasks.withType<Javadoc>().configureEach {
    options {
        this as StandardJavadocDocletOptions
        addBooleanOption("Xdoclint:none", true)
        encoding = "UTF-8"
        charSet("UTF-8")
        docEncoding = "UTF-8"
    }
}

configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
    // Central Portal integration. One task family serves both publishing modes:
    //   publishAllPublicationsToMavenCentralRepository         (plain upload; for
    //       -SNAPSHOT versions the plugin HTTP-deploys to
    //       https://central.sonatype.com/repository/maven-snapshots/)
    //   publishAndReleaseToMavenCentral                        (release upload that
    //       automatically triggers validation + publishing on the portal)
    // automaticRelease = true and validateDeployment = PUBLISHED make the release run
    // fully unattended: the build polls the deployment state on the portal until it
    // reports PUBLISHED and fails if Central's validation rejects the bundle.
    // That poll is bounded by the SONATYPE_CLOSE_TIMEOUT_SECONDS Gradle property
    // (default 900 s) and polled every SONATYPE_POLL_INTERVAL_SECONDS (default 5 s).
    // Central stays in PUBLISHING well past 15 minutes under load, so publish.yml sets
    // a larger close timeout and keeps waiting through the Publisher API if Gradle
    // gives up first — see "Wait out a slow Central deployment" there.
    // Credentials: mavenCentralUsername / mavenCentralPassword and
    // signingInMemoryKey / signingInMemoryKeyPassword Gradle properties — fed as
    // ORG_GRADLE_PROJECT_* environment variables by .github/workflows/publish.yml from
    // the CENTRAL_USERNAME / CENTRAL_PASSWORD / SIGNING_KEY(_PASSWORD) repo secrets.
    // SNAPSHOT versions are never signed.
    publishToMavenCentral(
        true, // automaticRelease
        com.vanniktech.maven.publish.DeploymentValidation.PUBLISHED,
    )
    signAllPublications()
    pom {
        name.set("simdjson-jvm")
        description.set(
            "High-performance JSON parsing on the JVM: a Java port of the simdjson C++ " +
                "library built on jdk.incubator.vector and VarHandles."
        )
        url.set("https://github.com/vpelikh/simdjson-jvm")
        inceptionYear.set("2026")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("vpelikh")
                name.set("vpelikh")
                url.set("https://github.com/vpelikh")
            }
        }
        scm {
            connection.set("scm:git:git://github.com/vpelikh/simdjson-jvm.git")
            developerConnection.set("scm:git:ssh://github.com/vpelikh/simdjson-jvm.git")
            url.set("https://github.com/vpelikh/simdjson-jvm")
        }
        issueManagement {
            system.set("GitHub Issues")
            url.set("https://github.com/vpelikh/simdjson-jvm/issues")
        }
    }
}

// ---------------------------------------------------------------------------
// Benchmark data
// ---------------------------------------------------------------------------
// The C++ toolchain gets its benchmark corpus from the simdjson-data repository
// (see c++/jsonexamples/CMakeLists.txt). This port mirrors that: the files that
// already ship with the port (twitter.json, citm_catalog.json,
// amazon_cellphones.ndjson) are used in place, and the rest are downloaded on
// demand into build/benchmark-data. Override the location with the
// SIMDJSON_BENCHMARK_DATA_DIR environment variable or the
// -Psimdjson.benchmark.dataDir property.
val benchmarkDataVersion = "master"
val benchmarkDataBaseUrl =
    "https://raw.githubusercontent.com/simdjson/simdjson-data/$benchmarkDataVersion/jsonexamples"
val benchmarkDataFiles = listOf(
    "twitter.json",
    "numbers.json",
    "amazon_cellphones.ndjson",
    "citm_catalog.json",
    "gsoc-2018.json",
    "random.json"
)
val benchmarkDataDir: File = providers.environmentVariable("SIMDJSON_BENCHMARK_DATA_DIR")
    .orElse(providers.gradleProperty("simdjson.benchmark.dataDir"))
    .map { file(it) }
    .getOrElse(layout.buildDirectory.dir("benchmark-data").get().asFile)

val downloadBenchmarkData = tasks.register("downloadBenchmarkData") {
    description = "Downloads the simdjson benchmark corpus into the benchmark data directory."
    group = "benchmark"
    outputs.dir(benchmarkDataDir)
    doLast {
        benchmarkDataDir.mkdirs()
        benchmarkDataFiles.forEach { name ->
            val target = File(benchmarkDataDir, name)
            if (target.exists() && target.length() > 0) {
                logger.lifecycle("benchmark data: $name already present ($target)")
                return@forEach
            }
            // Prefer files that already ship with the port.
            val local = File(rootDir, "c++/jsonexamples/$name")
            if (local.exists() && local.length() > 0) {
                local.copyTo(target, overwrite = true)
                logger.lifecycle("benchmark data: copied $name from c++/jsonexamples")
                return@forEach
            }
            val url = "$benchmarkDataBaseUrl/$name"
            logger.lifecycle("benchmark data: downloading $url")
            URI(url).toURL().openStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            logger.lifecycle("benchmark data: wrote $target (${target.length()} bytes)")
        }
    }
}

// ---------------------------------------------------------------------------
// JMH
// ---------------------------------------------------------------------------
jmh {
    jmhVersion = "1.37"
    // Validation-oriented defaults; override on the command line for real runs,
    // e.g. ./gradlew jmh -Pjmh.iterations=5 -Pjmh.warmupIterations=5
    warmupIterations = (project.findProperty("jmh.warmupIterations") as String?)?.toInt() ?: 3
    iterations = (project.findProperty("jmh.iterations") as String?)?.toInt() ?: 3
    fork = (project.findProperty("jmh.fork") as String?)?.toInt() ?: 1
    timeOnIteration = (project.findProperty("jmh.timeOnIteration") as String?) ?: "1s"
    resultFormat = (project.findProperty("jmh.resultFormat") as String?) ?: "JSON"
    (project.findProperty("jmh.include") as String?)?.let { includes.set(listOf(it)) }
    (project.findProperty("jmh.profilers") as String?)?.let { profilers.set(it.split(",")) }
    jvmArgs.addAll(
        listOf(
            "--add-modules=jdk.incubator.vector",
            "--enable-native-access=ALL-UNNAMED",
            // Register the benchmark data location for the forked JVM as well.
            "-DSIMDJSON_BENCHMARK_DATA_DIR=${benchmarkDataDir.absolutePath}"
        )
    )
    jvmArgsAppend.addAll(listOf("-Djdk.attach.allowAttachSelf=true"))
    // Forward the stage-2 walk selection into the forked benchmark JVM so the flat walk can be
    // A/B-compared on wide hosts: ./gradlew jmh -Pstage2.walk=flat
    (project.findProperty("stage2.walk") as String?)?.let {
        jvmArgsAppend.add("-Dsimdjson.stage2.walk=$it")
    }
}

// Make sure the corpus exists before any benchmark run.
tasks.named("jmh") { dependsOn(downloadBenchmarkData) }
tasks.named("jmhJar") { dependsOn(downloadBenchmarkData) }

// JMH's bytecode generator reflects over the compiled test/jmh classes. Those reach into
// jdk.incubator.vector (ByteVector appears in the stage-1 helper and allocation-test signatures),
// so the generator JVM must resolve that module or it fails with NoClassDefFoundError.
tasks.named<me.champeau.jmh.JmhBytecodeGeneratorTask>("jmhRunBytecodeGenerator") {
    jvmArgs.add("--add-modules=jdk.incubator.vector")
}

// The executable jar needs the vector module and native access; the JVM launcher ignores manifest
// Add-Modules, so document the flags rather than pretending the jar is self-launching:
//   java --add-modules=jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
//        -jar build/libs/simdjson-jvm-jmh.jar <benchmark>


// ---------------------------------------------------------------------------
// Shared benchmark support source set
// ---------------------------------------------------------------------------
// The corpus loaders, result differ, generators and the perfdiff/vector helpers are used by both
// the JMH benchmarks and the tests. They live in their own source set so the tests do not have to
// depend on the JMH source set (the JMH plugin adds `test` to the `jmh` compile classpath, so a
// test->jmh edge would create a task cycle).
val benchSupport = sourceSets.create("benchSupport") {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += output + sourceSets["main"].output
}

dependencies {
    "benchSupportImplementation"("org.openjdk.jmh:jmh-core:1.37")
    // The JMH benchmarks build on the support classes.
    jmhImplementation(files(benchSupport.output))
    // Third-party comparison benchmarks (src/jmh .../thirdparty/): Jackson 3 is only ever a
    // benchmark dependency, never a dependency of the library itself; jmhJar merges it into
    // the benchmark uber-jar.
    jmhImplementation("tools.jackson.core:jackson-databind:$jacksonVersion")
    // The tests exercise both the support classes and the benchmark classes.
    testImplementation(files(benchSupport.output))
}

tasks.named<JavaCompile>(benchSupport.compileJavaTaskName) {
    options.compilerArgs.addAll(listOf("--add-modules=jdk.incubator.vector"))
}

// Benchmarks are validated through their public interfaces in their own source set, which depends
// on the compiled JMH benchmarks. It is separate from `test` because the JMH plugin puts `test` on
// the `jmh` compile classpath, so a test->jmh edge would create a task cycle.
val benchTest = sourceSets.create("benchTest") {
    compileClasspath += sourceSets["main"].output + benchSupport.output
    runtimeClasspath += output + compileClasspath + sourceSets["main"].output + benchSupport.output
}

dependencies {
    "benchTestImplementation"("org.junit.jupiter:junit-jupiter:6.1.2")
    "benchTestRuntimeOnly"("org.junit.platform:junit-platform-launcher:6.1.2")
    "benchTestImplementation"("org.openjdk.jmh:jmh-core:1.37")
    "benchTestImplementation"("org.openjdk.jmh:jmh-generator-bytecode:1.37")
    // The third-party benchmarks reference Jackson; the validation tests drive them directly.
    "benchTestImplementation"("tools.jackson.core:jackson-databind:$jacksonVersion")
}

tasks.named<JavaCompile>(benchTest.compileJavaTaskName) {
    dependsOn("jmhClasses")
    classpath += files(sourceSets["jmh"].output)
    options.compilerArgs.addAll(listOf("--add-modules=jdk.incubator.vector"))
}

val benchTestTask = tasks.register<Test>("benchTest") {
    description = "Validates the JMH benchmarks through their public interfaces."
    group = "verification"
    testClassesDirs = benchTest.output.classesDirs
    classpath = benchTest.runtimeClasspath + files(sourceSets["jmh"].output)
    useJUnitPlatform()
    jvmArgs("--add-modules=jdk.incubator.vector", "--enable-native-access=ALL-UNNAMED")
    dependsOn("jmhClasses", downloadBenchmarkData)
    shouldRunAfter(tasks.named("test"))
}

// ---------------------------------------------------------------------------
// Coverage-guided fuzzing (Jazzer) — opt-in, separate source set
// ---------------------------------------------------------------------------
// The C++ project fuzzes its targets under libFuzzer/OSS-Fuzz (c++/fuzz/Fuzzing.md). The issue
// asks for a "JVM fuzzer (Jazzer) or seeded random-test harness". The deterministic seeded
// harness (SeededFuzzTest) is the default, always-on CI path (no extra dependency, reproducible,
// and it works on JDK 25). Jazzer is offered as an *additional* coverage-guided run because it
// finds input-dependent bugs a fixed corpus cannot, but it is deliberately isolated:
//   * its own source set, so adding one @FuzzTest does not change the `test` task;
//   * an external process on a non-modular classpath, because Jazzer's instrumentation is far
//     more reliable off the module path;
//   * an explicit `jazzerFuzz` task, because coverage-guided fuzzing is time-boxed and not a
//     deterministic pass/fail check.
val jazzerFuzz = sourceSets.create("jazzerFuzz") {
    // Reuse the fuzz drivers (FuzzData/FuzzTargets) and add the Jazzer @FuzzTest entry points,
    // which live outside src/test/java so the regular `test` task never sees the Jazzer imports.
    java.srcDir("src/test/java/org/simdjson/fuzz")
    java.srcDir("src/jazzerFuzz/java")
    compileClasspath += sourceSets["main"].output + configurations["testCompileClasspath"]
    runtimeClasspath += output + compileClasspath + sourceSets["main"].output
}

dependencies {
    "jazzerFuzzImplementation"("com.code-intelligence:jazzer-junit:0.30.0")
    "jazzerFuzzImplementation"("org.junit.jupiter:junit-jupiter:6.1.2")
    "jazzerFuzzRuntimeOnly"("org.junit.platform:junit-platform-launcher:6.1.2")
}

tasks.named<JavaCompile>(jazzerFuzz.compileJavaTaskName) {
    options.compilerArgs.addAll(listOf("--add-modules=jdk.incubator.vector"))
}

// The Jazzer JUnit runner fuzzes a single @FuzzTest method per JVM (and only replays the corpus
// for the others), so one `Test` task would exercise just one target. A per-target `Test` task is
// created instead, each forking its own JVM, and the aggregate `jazzerFuzz` runs them all so
// every target actually fuzzes.
val jazzerTargets = listOf(
    "domParser", "onDemand", "ndjson", "minify", "minifyImpl",
    "dumpAndPrint", "elementAccess", "pointerAndPath", "utf8", "padded"
)

val jazzerFuzzTask = tasks.register("jazzerFuzz") {
    description = "Coverage-guided fuzzing with Jazzer, one JVM per target (opt-in, time-boxed)."
    group = "verification"
    // Not a hermetic check: time-boxed fuzzing, never up to date.
    outputs.upToDateWhen { false }
}

jazzerTargets.forEach { target ->
    val perTarget = tasks.register<Test>("jazzerFuzz${target.replaceFirstChar { it.uppercase() }}") {
        description = "Coverage-guided fuzzing of the $target target."
        group = "verification"
        testClassesDirs = jazzerFuzz.output.classesDirs
        classpath = jazzerFuzz.runtimeClasspath
        useJUnitPlatform()
        filter {
            includeTestsMatching("org.simdjson.fuzz.JazzerTargets.$target")
        }
        jvmArgs(
            "--add-modules=jdk.incubator.vector",
            "--enable-native-access=ALL-UNNAMED",
            "-XX:+EnableDynamicAgentLoading"
        )
        // Coverage-guided mode needs a wall-clock budget; each method caps itself with
        // @FuzzTest(maxDuration) for the JUnit runner. maxDuration bounds total time but
        // cannot interrupt one pathological input, so a JUnit method timeout is added as a hard
        // backstop that keeps the aggregate task from ever hanging.
        environment("JAZZER_FUZZ", "1")
        systemProperty("junit.jupiter.execution.timeout.testable.method.default",
            (findProperty("jazzer.methodTimeout") as String?) ?: "90s")
        shouldRunAfter(tasks.named("test"))
        outputs.upToDateWhen { false }
    }
    jazzerFuzzTask.configure { dependsOn(perTarget) }
}

// The benchmark sources reach into jdk.incubator.vector to report the effective lane width.
tasks.withType<JavaCompile>().configureEach {
    if (name.contains("Jmh", ignoreCase = true)) {
        options.compilerArgs.addAll(listOf("--add-modules=jdk.incubator.vector"))
    }
}

// ---------------------------------------------------------------------------
// Performance regression harness (port of benchmark/dom/perfdiff.cpp +
// benchmark/dom/checkperf.cmake)
// ---------------------------------------------------------------------------
val perfRegression = tasks.register<JavaExec>("perfRegression") {
    description = "Runs the JMH performance regression detector (perfdiff equivalent)."
    group = "benchmark"
    dependsOn("jmhJar")
    classpath = files(tasks.named("jmhJar").map { it.outputs.files.singleFile })
    mainClass.set("org.simdjson.benchmark.perfdiff.PerfDiff")
    jvmArgs(
        "--add-modules=jdk.incubator.vector",
        "--enable-native-access=ALL-UNNAMED"
    )
    // Default to the perfdiff convention: compare build/results/jmh/results.json against
    // build/results/jmh/results-upstream.json. Override with -Pperfdiff.args="a.json b.json".
    val explicit = project.findProperty("perfdiff.args") as String?
    val resultsDir = layout.buildDirectory.dir("results/jmh").get().asFile
    args = if (explicit != null) {
        explicit.split(" ")
    } else {
        listOf(
            File(resultsDir, "results-upstream.json").absolutePath,
            File(resultsDir, "results.json").absolutePath
        )
    }
}

// JFR profiling helper: profile the JMH suite (or a single benchmark).
val jmhProfileJfr = tasks.register<JavaExec>("jmhProfileJfr") {
    description = "Runs the JMH suite with Java Flight Recorder profiling enabled."
    group = "benchmark"
    dependsOn("jmhJar", downloadBenchmarkData)
    classpath = files(tasks.named("jmhJar").map { it.outputs.files.singleFile })
    mainClass.set("org.openjdk.jmh.Main")
    val jfrDir = layout.buildDirectory.dir("jfr").get().asFile
    // JFR cannot create the target directory itself, so materialise it before the JVM starts.
    jfrDir.mkdirs()
    jvmArgs(
        "--add-modules=jdk.incubator.vector",
        "--enable-native-access=ALL-UNNAMED",
        // JMH propagates host JVM options to the forked benchmark JVM, so both would otherwise write
        // to the same file and corrupt it. %p expands to each JVM's pid, giving one valid recording
        // per process (the forked one is the interesting one).
        "-XX:StartFlightRecording=filename=$jfrDir/jmh-%p.jfr,settings=profile,dumponexit=true",
        "-Djdk.attach.allowAttachSelf=true"
    )
    args = (project.findProperty("jmh.args") as String?)?.split(" ")
        ?: listOf("-wi", "2", "-i", "3", "-f", "1")
}

// ---------------------------------------------------------------------------
// Vector API lane-width sweep (tuning: 128-bit vs 256-bit lanes)
// ---------------------------------------------------------------------------
// The JVM resolves ByteVector.SPECIES_PREFERRED once per process, so comparing widths requires one
// JVM per width. This task runs the structural-indexing benchmark once per width and prints the
// effective width plus the throughput, which is the "benchmark auto-selects best width" evidence.
val vectorWidthSweep = tasks.register("vectorWidthSweep") {
    description = "Runs the stage-1 benchmark at 128/256/512-bit vector widths and reports them."
    group = "benchmark"
    dependsOn("jmhJar", downloadBenchmarkData)
    val widths = (project.findProperty("vector.widths") as String?)?.split(",")
        ?: listOf("128", "256", "512")
    val benchmark = (project.findProperty("vector.benchmark") as String?) ?: "Stage1Benchmark"
    val jar = tasks.named("jmhJar").map { it.outputs.files.singleFile }
    val javaHome = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
        .map { it.metadata.installationPath.asFile.absolutePath + "/bin/java" }
    val execOps = objects.newInstance(InjectedExecOps::class.java).execOps
    doLast {
        val java = javaHome.get()
        widths.forEach { width ->
            logger.lifecycle("=== vector width $width bits ===")
            val jfrDir = layout.buildDirectory.dir("vector-width").get().asFile
            jfrDir.mkdirs()
            execOps.exec {
                commandLine(
                    java,
                    "-Djdk.incubator.vector.VECTOR_BITS=$width",
                    "--add-modules=jdk.incubator.vector",
                    "--enable-native-access=ALL-UNNAMED",
                    "-DSIMDJSON_BENCHMARK_DATA_DIR=${benchmarkDataDir.absolutePath}",
                    "-cp", jar.get().absolutePath,
                    "org.openjdk.jmh.Main",
                    benchmark,
                    "-wi", (project.findProperty("jmh.warmupIterations") ?: "2").toString(),
                    "-i", (project.findProperty("jmh.iterations") ?: "2").toString(),
                    "-f", "1",
                    "-r", (project.findProperty("jmh.timeOnIteration") ?: "500ms").toString(),
                    "-rf", "json",
                    "-rff", "$jfrDir/vector-$width.json"
                )
            }
        }
        logger.lifecycle("vector width sweep results written to "
            + layout.buildDirectory.dir("vector-width").get().asFile)
    }
}

// ---------------------------------------------------------------------------
// C++ baseline comparison (compare against the C++ reference on the same hardware)
// ---------------------------------------------------------------------------
// Builds and runs the small C++ simdjson DOM-parse driver that ships in
// src/jmh/cpp-baseline/, then compares its throughput with the JMH ParseBenchmark results.
val cppBaseline = tasks.register<Exec>("cppBaseline") {
    description = "Builds and runs the C++ simdjson DOM-parse baseline over the corpus."
    group = "benchmark"
    dependsOn(downloadBenchmarkData)
    val out = layout.buildDirectory.file("results/jmh/cpp-baseline.txt")
    val script = layout.projectDirectory.file("src/jmh/cpp-baseline/run-baseline.sh").asFile
    val iterations = (project.findProperty("cppBaseline.iterations") ?: "2000").toString()
    outputs.file(out)
    commandLine("bash", script.absolutePath, out.get().asFile.absolutePath, iterations)
}

val compareToCpp = tasks.register<JavaExec>("compareToCpp") {
    description = "Compares JMH ParseBenchmark results against the C++ baseline (same hardware)."
    group = "benchmark"
    dependsOn(cppBaseline, "jmhJar")
    classpath = files(tasks.named("jmhJar").map { it.outputs.files.singleFile })
    mainClass.set("org.simdjson.benchmark.baseline.CppBaselineComparison")
    jvmArgs("--add-modules=jdk.incubator.vector", "--enable-native-access=ALL-UNNAMED")
    val resultsDir = layout.buildDirectory.dir("results/jmh").get().asFile
    args(
        File(resultsDir, "cpp-baseline.txt").absolutePath,
        File(resultsDir, "results.json").absolutePath,
        benchmarkDataDir.absolutePath
    )
}
