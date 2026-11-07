buildscript {
    // AGP 9 compiles Kotlin through the Kotlin Gradle plugin, so the two must share a classloader: both load
    // here, once, for every module. AGP joins only when the Android modules do (settings.gradle.kts), so a
    // build without an Android SDK never downloads it.
    if (findProject(":app") != null) {
        dependencies {
            classpath(libs.android.gradle.plugin)
            // Applied by :app only when a google-services.json is supplied (D3); it reads AGP's variants, so it loads here too.
            classpath(libs.google.services.plugin)
            // androidx.baselineprofile (:app and :baselineprofile) reads AGP's variants too.
            classpath(libs.androidx.baselineprofile.gradle.plugin)
        }
    }
}

plugins {
    // `check` here as well, for build-logic's own tests (below).
    base
    alias(libs.plugins.kotlin.jvm) apply false
    // Serialization is versioned here to match Kotlin.
    alias(libs.plugins.kotlin.serialization) apply false
}

// build-logic's Android conventions have tests of their own (R8KeepCheckTest, the release build's R8 check); they run
// with `check` wherever the Android modules build, since only then is AGP, which they compile against, downloaded.
if (findProject(":app") != null) {
    tasks.named("check") { dependsOn(gradle.includedBuild("build-logic").task(":android-convention:test")) }
}
