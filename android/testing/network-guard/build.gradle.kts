plugins {
    id("clearlist.kotlin.library")
}

// The convention plugins put this module on every module's test runtime (NetworkGuard). JUnit is compile-only: a
// JVM module's tests bring JUnit 5, an Android module's JUnit 4.
dependencies {
    compileOnly(platform(libs.junit.bom))
    compileOnly(libs.junit.jupiter.api)
    compileOnly(libs.junit4)
    testImplementation(libs.junit4)
    testImplementation(libs.junit.platform.launcher)
    testImplementation(libs.okhttp)
    testImplementation(libs.okhttp.mockwebserver)
}

tasks.test {
    // Run only by the guard's own tests, which expect them to fail.
    exclude("**/fixtures/**")
}
