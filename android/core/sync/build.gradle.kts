plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.test)
    // CrossOutSyncTest checks a merged item's counts and Collected group as iOS's port does (ListStats, ListDetail.collected).
    testImplementation(project(":core:features-logic"))
    // IosSources, for ItemFactsStorageTest, which runs iOS's ItemFactsWireVectors.json.
    testImplementation(project(":testing:ios-sources"))
}

// PushE2ETest and SealedPushTest read the backend's push vectors (never a copy), and ItemFactsStorageTest iOS's wire
// vectors: an edit to either reruns them.
val sharedVectors =
    rootProject.layout.projectDirectory.files(
        "../supabase/tests/push-e2e-vectors.json",
        "../ios/ClearlistTests/ItemFactsWireVectors.json",
    )
tasks.withType<Test>().configureEach {
    inputs.files(sharedVectors).withPropertyName("sharedVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}
