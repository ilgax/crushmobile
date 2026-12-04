pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com\\.github\\.termux.*") }
        }
    }
}

rootProject.name = "crush-mobile"

include(":core:api")
include(":core:transport")
include(":core:theme")
include(":core:domain")
// :app needs the Android SDK (sdk.dir in local.properties or ANDROID_HOME).
// Skip it with -PskipApp=true (or when no SDK is found) so the JVM modules
// build anywhere.
val hasSdk = file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") } ||
    System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null
if (hasSdk && providers.gradleProperty("skipApp").orNull != "true") {
    include(":core:data")
    include(":app")
}
