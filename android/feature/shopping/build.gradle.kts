plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.shopping"
}

dependencies {
    // What the screen shows (ShoppingModeContent), the route (ShoppingItemOrdering) and Finish's rules (ShoppingTrip).
    implementation(project(":core:features-logic"))
    // The trip's ongoing notification asks once for permission to post (AskForNotifications).
    implementation(project(":core:platform"))
    // The summary's Scan Receipt: the receipt scanner for the list, then Finish.
    implementation(project(":feature:receipts"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The cover's window: its bars' icons (WindowCompat).
    implementation(libs.androidx.core.ktx)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// ShoppingSourcesTest reads the iOS views shopping ports (this repository's ios/), so a change there reruns it.
iosSourceInputs(
    "../ios/Clearlist",
    "ViewsShoppingModeView.swift",
    "ViewsCombineShoppingSheet.swift",
    "ViewsCombinedShoppingModeView.swift",
    "ModelsCombinedSession.swift",
    "ViewsComponentsVerticalBars.swift",
)
