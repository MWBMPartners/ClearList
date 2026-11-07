plugins {
    id("clearlist.android.library")
    // :core:sync, :core:network and :core:data have @Serializable types.
    alias(libs.plugins.kotlin.serialization)
}

// The JVM modules' sources, compiled once more as an Android library at the app's minSdk, only so that Android lint
// (part of `check`) reads them as the code the app runs on ART: NewApi with D8's backports, DefaultLocale and the
// rest. Lint can't do this from the JVM modules themselves: AGP lints each module on its own, and lint's API checks
// run only on Android modules (ApiDetector skips a Kotlin/JVM one, with or without `checkDependencies`). Compiling
// against android.jar also fails on any java.* API Android doesn't have. Nothing depends on this module.
val jvmModules = listOf("model", "common", "catalog", "sync", "network", "data", "features-logic", "wear")

android {
    namespace = "com.mwbm.clearlist.compat.lint"
}

androidComponents {
    onVariants { variant -> jvmModules.forEach { variant.sources.kotlin?.addStaticSourceDirectory("../../core/$it/src/main/kotlin") } }
}

dependencies {
    // What the JVM modules use, as their build files declare it (a missing one fails the compile here).
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.okhttp)
    implementation(libs.zxing.core)
}
