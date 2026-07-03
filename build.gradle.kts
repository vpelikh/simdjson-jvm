plugins {
    id("java-library")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.2")
}

tasks.compileJava {
    options.compilerArgs.addAll(listOf("--add-modules=jdk.incubator.vector"))
}

tasks.compileTestJava {
    options.compilerArgs.addAll(listOf("--add-modules=jdk.incubator.vector"))
}

tasks.test {
    jvmArgs("--add-modules=jdk.incubator.vector")
    useJUnitPlatform()
}
