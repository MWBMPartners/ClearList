plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
    // InMemorySessionStore, InMemoryInviteTokenStore and InMemoryAnthropicKeyStore, for the tests of every module that signs in.
    `java-test-fixtures`
}

dependencies {
    api(project(":core:sync"))
    api(libs.okhttp)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.kotlinx.coroutines.test)
}
