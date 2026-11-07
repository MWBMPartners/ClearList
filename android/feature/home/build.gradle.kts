plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.home"
}

dependencies {
    // The list store and repository (ListStore, ListRepository, ListDeleter), the cards' store and the account it shows.
    implementation(project(":core:data"))
    // Home's sections, counts, row words, cards and the open-list request (HomeContent, HomeRowSummary, OpenListRequest).
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    // Back leaves an archived list's read-only view before it closes the Archive sheet.
    implementation(libs.androidx.activity.compose)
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
