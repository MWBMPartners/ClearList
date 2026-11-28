plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.analytics"
}

dependencies {
    // The figures (Analytics, AnalyticsSnapshot, ItemLookup), the receipts screens' rules and the chart axes.
    implementation(project(":core:features-logic"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // Back from a receipt.
    implementation(libs.androidx.activity.compose)
    // FileProvider, which shares the Export sheet's files.
    implementation(libs.androidx.core.ktx)
    // Swift Charts' line, area, bar and donut marks (PLAN §2.2).
    implementation(libs.vico.compose)
    testImplementation(libs.turbine)
    // The view models over the real Room stores.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// ReceiptSplitSourcesTest and BillReceiptsSourcesTest read the Swift views their words come from (this repository's ios/): a change there reruns them.
iosSourceInputs(
    "../ios/Clearlist",
    "ViewsReceiptDetailView.swift",
    "ViewsGrocerySplitSheet.swift",
    "ViewsReceiptsHistoryView.swift",
)
