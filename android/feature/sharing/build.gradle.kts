plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.sharing"
}

dependencies {
    // The "group or this list only?" step before the sheet (ShareChoice).
    implementation(project(":feature:groups"))
    // Invites, members and the share text (OutgoingShare); the display-name rule (DisplayNames).
    implementation(project(":core:network"))
    // When an invite expires, as iOS says it (RelativeNamed), and how long ago activity happened (RelativeAge).
    implementation(project(":core:features-logic"))
    // Signed out, "Sign In" opens the sign-in sheet.
    implementation(project(":feature:auth"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The Android share sheet for an invite link, and knowing when it closes.
    implementation(libs.androidx.activity.compose)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// TripAdminSourcesTest and InviteSendSourcesTest read the Swift the sheet's words and identifiers come from: a change there reruns them.
iosSourceInputs(
    "../ios/Clearlist",
    "ViewsShareListSheet.swift",
    "UtilitiesTripAI*.swift",
    "ServicesMembership.swift",
    "ViewsComponentsCollaborationUI.swift",
    "ViewsDeleteAccountView.swift",
    "ServicesSharedListSyncEngine.swift",
)
