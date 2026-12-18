plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.home"
}

dependencies {
    // Home's sections, counts, row words, cards and the open-list request (HomeContent, HomeRowSummary, OpenListRequest).
    implementation(project(":core:features-logic"))
    // The group screens' words (docs/groups/DESIGN.md §5.3): the card's menu and counts.
    implementation(project(":feature:groups"))
    // Back leaves an archived list's read-only view before it closes the Archive sheet.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    testImplementation(libs.turbine)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}
