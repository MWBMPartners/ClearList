plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.bills"
}

dependencies {
    // BillMath, BillText, the editor's values, the pick banner's rule.
    implementation(project(":core:features-logic"))
    // The scanner whose review step is the bill editor (iOS ReceiptScannerView(purpose: .bill)).
    implementation(project(":feature:receipts"))
    // The menus (ContextMenu), as :feature:trip draws them.
    implementation(project(":feature:listdetail"))
    // The export provider the bill image is shared through.
    implementation(project(":feature:analytics"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    testImplementation(libs.turbine)
    // The bill stores over a real in-memory Room, as the screens use them.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// BillSourcesTest reads the Swift views the bill screens' words and identifiers come from: a change there reruns it.
iosSourceInputs(
    "../ios/Clearlist",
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
