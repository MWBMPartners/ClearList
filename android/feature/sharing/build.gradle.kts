plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.sharing"
}

dependencies {
    // The name prompt (DisplayNamePrompter) and the sync engine it saves through.
    implementation(project(":core:data"))
    // The display-name rule (DisplayNames).
    implementation(project(":core:network"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.compose.foundation)
    // The progress spinner while saving.
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The prompt over the real engine and auth client, against the engine's scripted server.
    testImplementation(testFixtures(project(":core:data")))
}
