plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.listdetail"
}

dependencies {
    // The list store, repository, purchase history and the sync engine the screen subscribes to.
    implementation(project(":core:data"))
    // The screen's content (ListDetailContent), sorting, budget and header rules.
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    // A shared list's screen asks once to post notifications, as iOS does.
    implementation(project(":core:platform"))
    // Item Details, opened by a row tap or View Details.
    implementation(project(":feature:itemdetail"))
    // Share List, opened by Share (or Manage) and the header's people.
    implementation(project(":feature:sharing"))
    // Start Shopping: its sheet, then shopping mode.
    implementation(project(":feature:shopping"))
    // The add bar's barcode scanner.
    implementation(project(":feature:barcode"))
    // The add bar's Scan text with camera (Scan List: the receipt scanner's camera and on-device text recognition).
    implementation(project(":feature:receipts"))
    // Back leaves Find a Place for the Event sheet.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    // The More menu and the alerts.
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
}

// EventSourcesTest, RecipeSourcesTest, ListLookSourcesTest, CrossOutSourcesTest, BillMenuSourcesTest and TripMenuSourcesTest read the Swift views their words come from: a change there
// reruns the tests.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include(
                    "ViewsListEventSheet.swift",
                    "ViewsPlaceSearchView.swift",
                    "ViewsWeatherStrip.swift",
                    "ViewsListDetailView.swift",
                    "ViewsBillsListView.swift",
                    "ViewsRecipeImportSheet.swift",
                    "ViewsComponentsListKinds.swift",
                    // CrossOutSourcesTest, BillMenuSourcesTest and TripMenuSourcesTest.
                    "ViewsComponentsItemRow.swift",
                    "ViewsArchivedListDetailView.swift",
                    "ViewsSettingsView.swift",
                    "UtilitiesCrossOut.swift",
                    "UtilitiesBillText.swift",
                    "ServicesSharedListItemMerge.swift",
                )
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
