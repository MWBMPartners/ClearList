plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.settings"
}

dependencies {
    // Shared List Alerts: whether the app may post, asking, and Android's notification settings.
    implementation(project(":core:platform"))
    // The display-name rule (DisplayNames), the app's link and the share text (ShareLinks, OutgoingShare).
    implementation(project(":core:network"))
    // The Currency picker's choices (CurrencyCatalog), the learned routes' rows and Export All Lists' text.
    implementation(project(":core:features-logic"))
    // Signed out, Account ▸ Sign In opens the sign-in sheet.
    implementation(project(":feature:auth"))
    // Data ▸ Export Spending… opens M11g's Export Spending sheet.
    implementation(project(":feature:analytics"))
    // ClearList V2 G8: the learned places' words on Learned Rules.
    implementation(project(":feature:inbox"))
    // Back leaves the Currency picker before it closes Settings; the Android share sheet and the mail app.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The app's version (PackageInfoCompat) and links as Uris (toUri).
    implementation(libs.androidx.core.ktx)
    // The view model over the app's DataStore settings, and the account over the real auth client and engine.
    testImplementation(project(":core:datastore"))
    testImplementation(libs.androidx.datastore.preferences)
    // Learned Shopping Routes and Data over the real Room stores.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
    testImplementation(libs.turbine)
    // A loyalty card's barcode read back from the screen's pixels, as a till's scanner reads it.
    testImplementation(libs.zxing.core)
}

// PaymentLinksSourcesTest reads the Swift views and rules Settings ▸ Payments' words, identifiers and rules come from: a change
// there reruns it.
iosSourceInputs(
    "../ios/Clearlist",
    "ViewsPaymentLinksSection.swift",
    "ViewsSettingsView.swift",
    "UtilitiesPaymentLinks.swift",
    // InboxSettingsSourcesTest (A-04).
    "ViewsInboxSettingsSection.swift",
    "ViewsInboxRulesView.swift",
    "ViewsInboxCaptureHelp.swift",
    "ServicesInboxRules.swift",
    "ServicesInboxSettings.swift",
)
