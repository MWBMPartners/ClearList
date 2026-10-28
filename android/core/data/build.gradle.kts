plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
    // The in-memory store and scripted backend, shared with `:core:database`'s tests of the engine over Room.
    `java-test-fixtures`
}

dependencies {
    api(project(":core:sync"))
    api(project(":core:network"))
    testImplementation(libs.kotlinx.coroutines.test)
}
