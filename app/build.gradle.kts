plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// versionCode = commit count so nightly and tagged builds (same applicationId) always increase.
fun gitOutput(vararg args: String): String? = runCatching {
    providers.exec { commandLine("git", *args) }.standardOutput.asText.get().trim().ifEmpty { null }
}.getOrNull()

// Nightly name: 0.<minor of the latest vX.Y.Z tag>.<commits since it>; 0.0.<count> before any tag.
fun nightlyVersionName(): String {
    val describe = gitOutput("describe", "--tags", "--match", "v[0-9]*.[0-9]*.[0-9]*", "--long")
    val m = describe?.let { Regex("""^v\d+\.(\d+)\.\d+-(\d+)-g[0-9a-f]+$""").matchEntire(it) }
    if (m != null) return "0.${m.groupValues[1]}.${m.groupValues[2]}"
    return gitOutput("rev-list", "--count", "HEAD")?.let { "0.0.$it" } ?: "0.0.0"
}

val appVersionCode = (findProperty("versionCode") as String?)?.toInt()
    ?: gitOutput("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1
val appVersionName = (findProperty("versionName") as String?) ?: nightlyVersionName()

android {
    namespace = "dev.ilgax.crushmobile"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "dev.ilgax.crushmobile"
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
    }

    // CI signs debug and release with one keystore (CRUSH_KEYSTORE, decoded from a repo secret) so
    // nightly and release builds are the same app. Never committed. Without it: local debug key, unsigned release.
    val ciKeystore = System.getenv("CRUSH_KEYSTORE")?.takeIf { it.isNotEmpty() }
    if (ciKeystore != null) {
        signingConfigs {
            create("ci") {
                storeFile = file(ciKeystore)
                storePassword = System.getenv("CRUSH_KEYSTORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("CRUSH_KEY_ALIAS") ?: "crushmobile"
                keyPassword = System.getenv("CRUSH_KEYSTORE_PASSWORD") ?: "android"
            }
        }
    }

    buildTypes {
        debug {
            if (ciKeystore != null) signingConfig = signingConfigs.getByName("ci")
        }
        release {
            isMinifyEnabled = false
            if (ciKeystore != null) signingConfig = signingConfigs.getByName("ci")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            // The terminal host's end-to-end test runs a real `crush server` (skipped without one).
            (providers.gradleProperty("crushBin").orNull ?: System.getenv("CRUSH_BIN"))?.let { bin -> it.environment("CRUSH_BIN", bin) }
        }
    }
}

// Hilt 2.61's processors read Kotlin metadata with kotlin-metadata-jvm 2.4, but Kotlin 2.5
// emits metadata 2.5: force a reader that understands it on every configuration.
configurations.configureEach {
    resolutionStrategy.force("org.jetbrains.kotlin:kotlin-metadata-jvm:${libs.versions.kotlin.get()}")
}

dependencies {
    implementation(project(":core:api"))
    implementation(project(":core:transport"))
    implementation(project(":core:theme"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.markdown.m3)
    implementation(libs.markdown.code)
    implementation(libs.termux.terminal.view)
    implementation(libs.termux.terminal.emulator)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(testFixtures(project(":core:transport")))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
