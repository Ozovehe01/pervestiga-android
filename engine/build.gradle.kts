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
    implementation(libs.xz)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}

// What keeps a cell's outputs is one file, the phone's built-in Python's and this Linux's (PhoneMachine.cell).
tasks.processResources { from("../app/src/main/python/pv_capture.py") { into("linux") } }

tasks.test {
    maxParallelForks = 3 // the Linux tests wait more than they work
    environment("LC_ALL", "C.UTF-8") // file names are UTF-8 on Android, whatever this machine says
    // The Ruff tests run the real binary when scripts/fetch-ruff.sh has put one for this machine here.
    systemProperty("ruff.bin", rootProject.file("build/ruff-host/ruff").absolutePath)
    // The workspace's Linux, with this machine's PRoot, when scripts/fetch-linux.sh has put its files here.
    systemProperty("linux.image", rootProject.file("app/src/main/jniLibs/${if (System.getProperty("os.arch") == "aarch64") "arm64-v8a" else "x86_64"}/liblinux.so").absolutePath)
    systemProperty("linux.proot", rootProject.file("build/linux-host/proot").absolutePath)
    // The phones' faster engine instead, on an ARM computer (scripts/build-pvroot.sh): -Plinux.fast.
    if (providers.gradleProperty("linux.fast").isPresent) systemProperty("linux.fast", rootProject.file("app/src/main/jniLibs/arm64-v8a").absolutePath)
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
