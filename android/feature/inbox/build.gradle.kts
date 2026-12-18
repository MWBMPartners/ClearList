plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.inbox"
}

dependencies {
    // Money in a receipt's lines (CurrencyFormat) and the payload rules (InboxPayloads, in :core:data).
    implementation(project(":core:features-logic"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The sheet's rows over a real Room store (the view model's tests) and the fake device RPCs.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:database")))
}

// InboxSourcesTest reads the iOS sheet it ports (this repository's ios/), so a change there reruns it.
iosSourceInputs(
    "../ios",
    "Clearlist/UtilitiesInboxSheetModel.swift",
    "Clearlist/ViewsInboxSheet.swift",
    "Clearlist/ViewsInboxRow.swift",
    "Clearlist/ViewsInboxHeadsUp.swift",
    "Clearlist/ViewsInboxReconcile.swift",
    "Clearlist/UtilitiesInboxReconcileText.swift",
    "Clearlist/ViewsHomeView.swift",
)
