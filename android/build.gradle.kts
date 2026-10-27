plugins {
    // The Kotlin JVM plugin comes from build-logic; serialization is versioned here to match it.
    alias(libs.plugins.kotlin.serialization) apply false
}
