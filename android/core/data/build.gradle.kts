plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:sync"))
    api(project(":core:network"))
    testImplementation(libs.kotlinx.coroutines.test)
}
