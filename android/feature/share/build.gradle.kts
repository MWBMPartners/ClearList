plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.share"
}

dependencies {
    // What a share brings in and the sheet's rules (SharedContent, ShareForm, ShareImport).
    implementation(project(":core:features-logic"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.core.ktx)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// ShareSourcesTest reads the iOS share extension it ports (this repository's ios/), so a change there reruns it.
iosSourceInputs(
    "../ios",
    "ClearlistShare/ShareView.swift",
    "ClearlistShare/ShareViewController.swift",
    "Clearlist/ContentView.swift",
)
