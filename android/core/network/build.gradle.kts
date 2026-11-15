plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:sync"))
    api(libs.okhttp)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.kotlinx.coroutines.test)
}
