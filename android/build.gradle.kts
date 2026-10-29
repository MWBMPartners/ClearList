buildscript {
    // AGP 9 compiles Kotlin through the Kotlin Gradle plugin, so the two must share a classloader: both load
    // here, once, for every module. AGP joins only when the Android modules do (settings.gradle.kts), so a
    // build without an Android SDK never downloads it.
    if (findProject(":app") != null) {
        dependencies {
            classpath(libs.android.gradle.plugin)
            // Applied by :app only when a google-services.json is supplied (D3); it reads AGP's variants, so it loads here too.
            classpath(libs.google.services.plugin)
        }
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    // Serialization is versioned here to match Kotlin.
    alias(libs.plugins.kotlin.serialization) apply false
}
