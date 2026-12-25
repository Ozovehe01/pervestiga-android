import java.util.Properties
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.chaquopy)
}

// One place for the client config (ETC): app/pervestiga.properties.
val config = Properties().apply { file("pervestiga.properties").inputStream().use(::load) }
fun cfg(key: String): String = requireNotNull(config.getProperty(key)) { "pervestiga.properties is missing $key" }
val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
// Android installs an update only over a lower versionCode. The repo moved to a new GitHub account and
// its run numbers began again at 1, below the builds people installed before, so codes start at
// 10,000 (versionName 0.2.<run>): every build from now on installs over any earlier one.
val versionBase = 10_000

android {
    namespace = "app.pervestiga"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.pervestiga"
        minSdk = 26
        targetSdk = 35
        versionCode = versionBase + runNumber
        versionName = "0.2.$runNumber"
        buildConfigField("String", "SUPABASE_URL", "\"${cfg("supabaseUrl")}\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"${cfg("supabaseAnonKey")}\"")
        buildConfigField("String", "WEB_URL", "\"${cfg("webUrl")}\"")
        buildConfigField("String", "GOOGLE_SERVER_CLIENT_ID", "\"${cfg("googleServerClientId")}\"")
        // Python and Ruff are native, one copy per ABI. A plain build is the phone APK:
        // Both ARM chip types in one when built by hand. CI builds one APK per chip type instead
        // (-Pabi=arm64-v8a is pervestiga.apk, -Pabi=armeabi-v7a is pervestiga-32bit.apk), plus
        // -Pabi=x86_64 for the emulator.
        ndk { abiFilters += (providers.gradleProperty("abi").orNull?.split(",") ?: listOf("arm64-v8a", "armeabi-v7a")) }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // A fixed sideload key, committed on purpose so every CI build installs over the
    // last one. It is NOT a Play Store key; replace it before publishing anywhere.
    signingConfigs {
        create("sideload") {
            storeFile = file("debug-ci.keystore")
            storePassword = "pervestiga"
            keyAlias = "pervestiga"
            keyPassword = "pervestiga"
        }
    }

    buildTypes {
        debug { signingConfig = signingConfigs.getByName("sideload") }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("sideload")
        }
    }

    // The screens' parts that need nothing of Android (ui/): the desktop app has them too.
    sourceSets["main"].kotlin.srcDir("../ui/src/main/kotlin")

    // The instrumented Ruff test checks the device binary against the web fixture the JVM tests use.
    sourceSets["androidTest"].resources.srcDir("../engine/src/test/resources")

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Ruff ships as lib/<abi>/libruff.so; it has to be unpacked to the native library dir to run.
    // So do the workspace's Linux programs (scripts/fetch-linux.sh), kept exactly as fetched; liblinux.so is an archive.
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += setOf("**/libproot*.so", "**/libpvroot*.so", "**/libtalloc.so", "**/libandroid-shmem.so", "**/liblinux.so") } }
    // Phones have pvroot alone, which is for 64-bit ARM; PRoot and its libraries are for the emulator.
    packaging { jniLibs { excludes += listOf("libproot*.so", "libtalloc.so", "libandroid-shmem.so").flatMap { listOf("lib/arm64-v8a/$it", "lib/armeabi-v7a/$it") } + "lib/armeabi-v7a/liblinux.so" } }
    packaging { resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/INDEX.LIST", "/META-INF/io.netty.versions.properties") } }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.navigation.compose)
    implementation(project(":engine"))
    implementation(libs.credentials)
    implementation(libs.credentials.play)
    implementation(libs.googleid)
    implementation(libs.jlatexmath)
    implementation(platform(libs.supabase.bom))
    implementation(libs.supabase.auth)
    implementation(libs.supabase.postgrest)
    implementation(libs.supabase.storage)
    implementation(libs.androidsvg)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.work.runtime)
    implementation(libs.markdown.m3)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.coroutines.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// Embedded CPython for on-device runs (PythonService). Packages are bundled at build
// time; the web's Pyodide loads others on demand, which a phone without pip can't.
chaquopy {
    defaultConfig {
        version = "3.13"
        pip {
            // Native packages for armeabi-v7a are built by scripts/build-python-armv7.sh (Chaquopy's
            // index has cp313 for 64-bit only); the pins are the versions its recipes build, so both
            // ABIs get the same ones (one list: scripts/python-armv7-packages.txt).
            options("--find-links", rootProject.file("build/python-armv7/wheels").path)
            // The NumPy-2 scientific stack (numpy ... scipy, scikit-learn), built for every ABI by
            // scripts/build-python-sci.sh; its OpenBLAS ships as the pervestiga-openblas wheel.
            options("--find-links", rootProject.file("build/python-sci/wheels").path)
            fun pins(list: String) = rootProject.file(list).readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
                .map { val (name, version) = it.split(Regex("\\s+")); "${if (name == "openblas") "pervestiga-openblas" else name}==$version" }
            (pins("scripts/python-armv7-packages.txt") + pins("scripts/python-sci-packages.txt")).forEach { install(it) }
            // Pure Python: plotting libraries the capture module knows. Bokeh < 3.4 (kept from when
            // contourpy was Chaquopy's 1.0.7; 3.4+ is now possible); jsonschema < 4.18 avoids rpds-py (Rust).
            install("plotly")
            install("bokeh<3.4")
            install("seaborn")
            install("altair")
            install("jsonschema<4.18")
            // The phone's own files (data/PhoneStore.kt): Excel and PDF (core PythonImports.kt PHONE_PYTHON).
            install("openpyxl==3.1.5")
            install("pypdf==7.2.0")
            // pyparsing 3.3 deprecates camelCase names older matplotlib calls (imports printed warnings).
            install("pyparsing<3.3")
        }
    }
}

// The packages, packed for a small download (what the app never opens left out): scripts/pack-python.py.
interface Commands { @get:Inject val run: ExecOperations }
tasks.matching { it.name.matches(Regex("generate.*PythonRequirementsAssets")) }.configureEach {
    val script = rootProject.file("scripts/pack-python.py")
    val commands = objects.newInstance<Commands>()
    inputs.file(script)
    doLast {
        outputs.files.asFileTree.filter { it.name.endsWith(".imy") }.forEach { commands.run.exec { commandLine("python3", "-I", script.path, it.path) } }
    }
}

// The native library the APK bundles besides Python: Ruff (scripts/build-ruff-android.sh; without it, no Autofix).
tasks.named("preBuild") {
    doFirst {
        for (abi in android.defaultConfig.ndk.abiFilters) {
            check(file("src/main/jniLibs/$abi/libruff.so").exists()) { "Missing Ruff for $abi: run scripts/build-ruff-android.sh" }
        }
    }
}
