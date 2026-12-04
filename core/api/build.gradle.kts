import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(21) }

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.okhttp)
    api(libs.okhttp.sse)

    testImplementation(project(":core:transport"))
    testImplementation(testFixtures(project(":core:transport")))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// Integration tests need a Crush v0.105.0 binary. Resolution order:
// -PcrushBin=<path>, then $CRUSH_BIN. When neither is set the integration tests
// skip themselves (Assumptions).
tasks.test {
    useJUnitPlatform()
    val bin = providers.gradleProperty("crushBin").orNull
        ?: System.getenv("CRUSH_BIN")
    if (bin != null) environment("CRUSH_BIN", bin)
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}
