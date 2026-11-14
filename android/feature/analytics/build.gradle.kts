plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.analytics"
}

dependencies {
    // The receipts, cards, household and check-offs the tab reads (AnalyticsStore), the nutrition cache, the currency.
    implementation(project(":core:data"))
    // The figures (Analytics, AnalyticsSnapshot, ItemLookup), the receipts screens' rules and the chart axes.
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.compose.foundation)
    // The sort menu and the delete confirmation.
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // Back from a receipt.
    implementation(libs.androidx.activity.compose)
    // FileProvider, which shares the Export sheet's files.
    implementation(libs.androidx.core.ktx)
    // Swift Charts' line, area, bar and donut marks (PLAN §2.2).
    implementation(libs.vico.compose)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    // The view models over the real Room stores.
    testImplementation(project(":core:database"))
}

// ReceiptSplitSourcesTest and BillReceiptsSourcesTest read the Swift views their words come from (this repository's ios/): a change there reruns them.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include(
                    "ViewsReceiptDetailView.swift",
                    "ViewsGrocerySplitSheet.swift",
                    "ViewsReceiptsHistoryView.swift",
                )
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
