plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
}

android {
    namespace = "com.mwbm.clearlist.core.platform"
}

dependencies {
    // DueReminderAlarms and NotificationPrompt (:core:data) are implemented and used here; the notices are
    // ListNotifications' (:core:features-logic).
    api(project(":core:data"))
    // The app's style shades a list's colour for the ongoing notices (ListColors).
    implementation(project(":core:designsystem"))
    // Notification channels and posting (NotificationCompat, NotificationManagerCompat), alarms (AlarmManagerCompat).
    implementation(libs.androidx.core.ktx)
    // The Smart Inbox upload worker (InboxUploadWork): network-constrained, with backoff.
    implementation(libs.androidx.work.runtime)
    // Asking for POST_NOTIFICATIONS from a screen.
    implementation(libs.androidx.activity.compose)
    // Store arrival alerts (M12i): geofences around saved stores and the position a store is saved at.
    implementation(libs.play.services.location)
    // Opening an item's link in Custom Tabs (M1, LinkOpener), as iOS opens it in SFSafariViewController.
    implementation(libs.androidx.browser)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.work.testing)
    // InMemoryInboxCaptureKeyStore.
    testImplementation(testFixtures(project(":core:network")))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // The Activity a Compose test hosts its screen in (ShakeSensorTest's lifecycle).
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.kotlinx.coroutines.test)
    // The main looper run with a deadline (MainLooper), as every Robolectric test runs it.
    testImplementation(project(":testing:screenshot"))
}
