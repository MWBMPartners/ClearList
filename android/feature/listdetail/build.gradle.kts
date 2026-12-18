plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.listdetail"
}

dependencies {
    // The screen's content (ListDetailContent), sorting, budget and header rules.
    implementation(project(":core:features-logic"))
    // A shared list's screen asks once to post notifications, as iOS does.
    implementation(project(":core:platform"))
    // The pending-tick words, the review sheet, the history and List Rules (docs/groups/DESIGN.md §5.3 7-9).
    implementation(project(":feature:groups"))
    // The wire types of a review (ReviewAction) and the removal refusals.
    implementation(project(":core:network"))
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
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    testImplementation(libs.turbine)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// EventSourcesTest, RecipeSourcesTest, ListLookSourcesTest, CrossOutSourcesTest, BillMenuSourcesTest and TripMenuSourcesTest read the Swift views their words come from: a change there
// reruns the tests.
iosSourceInputs(
    "../ios/Clearlist",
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
