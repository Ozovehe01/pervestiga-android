// The on-device engine that needs no Android: Ruff (the official static binary, run as a
// process). Plain JVM, so the same code is tested on the build machine.
plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core"))
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}

tasks.test {
    // The Ruff tests run the real binary when scripts/fetch-ruff.sh has put one for this machine here.
    systemProperty("ruff.bin", rootProject.file("build/ruff-host/ruff").absolutePath)
    // The workspace's Linux, with this machine's PRoot, when scripts/fetch-linux.sh has put its files here.
    systemProperty("linux.image", rootProject.file("app/src/main/jniLibs/${if (System.getProperty("os.arch") == "aarch64") "arm64-v8a" else "x86_64"}/libalpine.so").absolutePath)
    systemProperty("linux.proot", rootProject.file("build/linux-host/proot").absolutePath)
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
