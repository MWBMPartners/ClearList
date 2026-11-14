plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.bills"
}

dependencies {
    // The bill stores, the shared bills' sync, the scanner's AI read and the banner store.
    implementation(project(":core:data"))
    // BillMath, BillText, the editor's values, the pick banner's rule.
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    // The scanner whose review step is the bill editor (iOS ReceiptScannerView(purpose: .bill)).
    implementation(project(":feature:receipts"))
    // The menus (ContextMenu), as :feature:trip draws them.
    implementation(project(":feature:listdetail"))
    // The export provider the bill image is shared through.
    implementation(project(":feature:analytics"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    // The bill stores over a real in-memory Room, as the screens use them.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
}

// BillSourcesTest reads the Swift views the bill screens' words and identifiers come from: a change there reruns it.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include(
                    "ViewsBill*.swift",
                    "ViewsComponentsBillLineRow.swift",
                    "UtilitiesBill*.swift",
                    "ViewsCurrencyPickerView.swift",
                    // M8: Balances, Settle Up, Add Expense, Recurring Bills and their pure parts (BalanceSourcesTest).
                    "ViewsBalancesView.swift",
                    "ViewsSettleUpSheet.swift",
                    "ViewsQuickExpenseSheet.swift",
                    "ViewsRecurringBillsView.swift",
                    "ViewsPaymentLinksSection.swift",
                    "UtilitiesBalance*.swift",
                    "UtilitiesExpenseForm.swift",
                    "UtilitiesRecurrence.swift",
                    "UtilitiesPaymentLinks.swift",
                    "ServicesBalanceActions.swift",
                    "ServicesSharedBills.swift",
                )
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
