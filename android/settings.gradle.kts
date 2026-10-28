pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Only Google's own artifacts come from Google Maven, so other lookups never wait on it.
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
                // ZXing is published to Maven Central only.
                excludeGroup("com.google.zxing")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "clearlist-android"

// Pure Kotlin/JVM modules: always built, no Android SDK needed (PLAN.md §2.1).
include(
    ":core:model",
    ":core:common",
    ":core:catalog",
    ":core:sync",
    ":core:network",
    ":core:data",
    ":core:features-logic",
)

// Android modules join the build only where an SDK exists, so `./gradlew check`
// works everywhere. Pass -Pclearlist.android=true to force them on.
val androidSdkAvailable = providers.gradleProperty("clearlist.android").orNull == "true" ||
    providers.environmentVariable("ANDROID_HOME").isPresent ||
    providers.environmentVariable("ANDROID_SDK_ROOT").isPresent ||
    file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
if (androidSdkAvailable) {
    include(
        ":core:database",
        ":core:designsystem",
        ":app",
    )
}
