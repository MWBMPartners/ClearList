plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.newlist"
}

dependencies {
    // The templates it starts from, the repository that creates the list, Settings' defaults and the receipts
    // behind the suggested budget.
    implementation(project(":core:data"))
    // The form's rules (NewListForm, ListTemplates), list kinds and the suggested budget (Analytics).
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.compose.foundation)
    // Ripples on the chips, kinds and swatches.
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
