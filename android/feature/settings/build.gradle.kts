plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.settings"
}

dependencies {
    // The settings every row writes (AppSettings) and the account's name and Sign Out (SettingsAccount).
    implementation(project(":core:data"))
    // Shared List Alerts: whether the app may post, asking, and Android's notification settings.
    implementation(project(":core:platform"))
    // The display-name rule (DisplayNames), the app's link and the share text (ShareLinks, OutgoingShare).
    implementation(project(":core:network"))
    // The Currency picker's choices (CurrencyCatalog), the learned routes' rows and Export All Lists' text.
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    // Signed out, Account ▸ Sign In opens the sign-in sheet.
    implementation(project(":feature:auth"))
    // Data ▸ Export Spending (CSV) opens M11g's Export Data sheet.
    implementation(project(":feature:analytics"))
    implementation(libs.androidx.compose.foundation)
    // Ripples, the menus, the confirmation and the progress spinner.
    implementation(libs.androidx.compose.material3)
    // Back leaves the Currency picker before it closes Settings; the Android share sheet and the mail app.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The app's version (PackageInfoCompat) and links as Uris (toUri).
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The view model over the app's DataStore settings, and the account over the real auth client and engine.
    testImplementation(project(":core:datastore"))
    testImplementation(libs.androidx.datastore.preferences)
    testImplementation(testFixtures(project(":core:data")))
    // Learned Shopping Routes and Data over the real Room stores.
    testImplementation(project(":core:database"))
    testImplementation(libs.turbine)
    // A loyalty card's barcode read back from the screen's pixels, as a till's scanner reads it.
    testImplementation(libs.zxing.core)
}

// PaymentLinksSourcesTest reads the Swift views and rules Settings ▸ Payments' words, identifiers and rules come from: a change
// there reruns it.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include("ViewsPaymentLinksSection.swift", "ViewsSettingsView.swift", "UtilitiesPaymentLinks.swift")
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
