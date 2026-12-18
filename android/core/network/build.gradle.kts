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
    // IosSources, for the source-pin tests that read the iOS app's Swift (TripAiSourcesTest).
    testImplementation(project(":testing:ios-sources"))
}

// TripAiSourcesTest reads these iOS files, so an edit there fails it here and reruns it.
val iosTripAiSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosTripAiSources) {
                include("*TripAI*.swift")
                // InboxSourcesTest: the words of the settings, rules and export models (A-04).
                include("ServicesInboxRules.swift", "ServicesInboxSettings.swift", "ServicesInboxExport.swift", "ServicesInboxNotify.swift")
            },
        ).withPropertyName("iosTripAiSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
