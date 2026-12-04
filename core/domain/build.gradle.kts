plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core:api"))
    api(project(":core:transport"))
    api(project(":core:theme"))
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)

    testImplementation(testFixtures(project(":core:transport")))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    val bin = providers.gradleProperty("crushBin").orNull ?: System.getenv("CRUSH_BIN")
    if (bin != null) environment("CRUSH_BIN", bin)
    testLogging { events("passed", "skipped", "failed") }
}
