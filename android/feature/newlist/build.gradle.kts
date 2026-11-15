plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.newlist"
}

dependencies {
    // The form's rules (NewListForm, ListTemplates), list kinds and the suggested budget (Analytics).
    implementation(project(":core:features-logic"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    testImplementation(libs.turbine)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}
