plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
    // The in-memory store and scripted backend, shared with `:core:database`'s tests of the engine over Room.
    `java-test-fixtures`
}

dependencies {
    api(project(":core:sync"))
    api(project(":core:network"))
    // The rules the repositories write by (add, reorder, emoji memory), and the types the stores hold (PurchaseRecord, LearnedStoreLayout).
    api(project(":core:features-logic"))
    // The watch's snapshot, ticks and answers (WatchCompanion).
    api(project(":core:wear"))
    // The in-memory session, invite-token and API-key stores, and the watch's in-memory blob store, its tests sign in with.
    testImplementation(testFixtures(project(":core:network")))
    testImplementation(testFixtures(project(":core:wear")))
    // IosSources, for the source-pin tests.
    testImplementation(project(":testing:ios-sources"))
    testImplementation(libs.kotlinx.coroutines.test)
    // The receipt scanner's AI read (ClaudeReceiptService) over real HTTP.
    testImplementation(libs.okhttp.mockwebserver)
}

// IosSettingsSourcesTest reads the iOS app's Swift files (this repository's ios/), so a key iOS adds fails it here.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(fileTree(iosSources) { include("*.swift") })
        .withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.iosSources", iosSources.asFile.absolutePath)
}

// The vector tests read the backend's shared vectors from its tests folder (never a copy), so an edit there reruns them.
val backendVectors =
    rootProject.layout.projectDirectory
        .dir("../supabase/tests")
        .asFileTree
        .matching { include("*-vectors.json") }
tasks.withType<Test>().configureEach {
    inputs.files(backendVectors).withPropertyName("backendVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}
