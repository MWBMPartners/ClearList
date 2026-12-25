plugins {
    id("clearlist.android.library")
    id("clearlist.android.room")
}

android {
    namespace = "com.mwbm.clearlist.core.database"
    // inMemoryClearlistDatabase, the one in-memory database every test of the stores and screens opens.
    testFixtures.enable = true
}

dependencies {
    api(project(":core:model"))
    api(project(":core:features-logic"))
    // The store interfaces implemented here (SharedListStore, NutritionCacheStore) and the engine its tests drive.
    api(project(":core:data"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.robolectric)
    // One cursor window filled at a time (SerializedSQLiteConnection), as every Robolectric test runs Room; the module
    // brings Compose's test rule, whose version is the BOM's.
    testImplementation(project(":testing:screenshot"))
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    // The engine's fake server, and DataStore preferences, for the engine-over-Room tests.
    testImplementation(testFixtures(project(":core:data")))
    testImplementation(testFixtures(project(":core:network")))
    testImplementation(testFixtures(project(":core:database")))
    testImplementation(project(":core:datastore"))
}

dependencies {
    testImplementation(project(":testing:ios-sources"))
}

// TripAiSnapshotOverRoomTest reads the iOS tree's vectors and InboxReconcileApplyTest the backend's guard cases (never a
// copy): an edit to either reruns them.
val sharedVectors =
    rootProject.layout.projectDirectory.files(
        "../ios/ClearlistTests/TripAISnapshotVectors.json",
        "../supabase/tests/inbox-reconcile-guard-cases.json",
        "../android/core/designsystem/src/main/assets/kinds.txt",
        "../android/core/designsystem/src/main/assets/item-icons.txt",
    )
tasks.withType<Test>().configureEach {
    inputs.files(sharedVectors).withPropertyName("sharedVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}
