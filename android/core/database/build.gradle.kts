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

// TripAiSnapshotOverRoomTest reads ios/ClearlistTests/TripAISnapshotVectors.json itself.
dependencies {
    testImplementation(project(":testing:ios-sources"))
}

val iosTripAiVectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/TripAISnapshotVectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(iosTripAiVectors).withPropertyName("tripAiSnapshotVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// InboxReconcileApplyTest reads the shared guard cases from the backend's tests folder (never a copy), so an edit there reruns it.
val inboxGuardCases = rootProject.layout.projectDirectory.file("../supabase/tests/inbox-reconcile-guard-cases.json")
tasks.withType<Test>().configureEach {
    inputs.file(inboxGuardCases).withPropertyName("inboxReconcileGuardCases").withPathSensitivity(PathSensitivity.RELATIVE)
}
