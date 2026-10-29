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
    // The sync engine's sharing flows, the name prompt (DisplayNamePrompter), invite links (InviteSharing) and the list
    // store the sheet reads.
    implementation(project(":core:data"))
    // Invites, members and the share text (OutgoingShare); the display-name rule (DisplayNames).
    implementation(project(":core:network"))
    // When an invite expires, as iOS says it (RelativeNamed), and how long ago activity happened (RelativeAge).
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    // Signed out, "Sign In" opens the sign-in sheet.
    implementation(project(":feature:auth"))
    implementation(libs.androidx.compose.foundation)
    // The menus, the confirmations and the progress spinner.
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The Android share sheet for an invite link, and knowing when it closes.
    implementation(libs.androidx.activity.compose)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
}
