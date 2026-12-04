plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.newlist"
}

dependencies {
    // The form's rules (NewListForm, ListTemplates), list kinds and the suggested budget (Analytics).
    implementation(project(":core:features-logic"))
    // Find a Place, behind a new trip's Where row (F2 §1.1).
    implementation(project(":feature:listdetail"))
    // BackHandler: Back from Find a Place returns to the form, not out of the sheet.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    testImplementation(libs.turbine)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// NewListSourcesTest reads the Swift the trip rows' words and identifiers come from: a change there reruns it.
iosSourceInputs("../ios/Clearlist", "ViewsNewListSheet.swift")
