plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.widget"
}

dependencies {
    // What each size shows (WidgetContent), the countdown and the lists as the widget sees them (WidgetSnapshots).
    implementation(project(":core:features-logic"))
    // AppEntry: the app's Activity, not the launcher alias the style picks.
    implementation(project(":core:platform"))
    // Jetpack Glance (PLAN §2.2): the widget's views, its receiver and actions.
    implementation(libs.androidx.glance.appwidget)
    // Material You: GlanceTheme.colors, the system's dynamic palette, for the widget's "Material You" style (DESIGN W8).
    implementation(libs.androidx.glance.material3)
    // Each widget's chosen list is kept in Glance's Preferences state (the app's DataStore version, not Glance's older one).
    implementation(libs.androidx.datastore.preferences)
    // The periodic refresh and the redraw at the countdown's next change.
    implementation(libs.androidx.work.runtime)
    // Select List: a Compose screen.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    // The widget's content checked as Glance composes it (runGlanceAppWidgetUnitTest).
    testImplementation(libs.androidx.glance.appwidget.testing)
    testImplementation(libs.androidx.work.testing)
    // A row's tick over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// WidgetSourcesTest reads the iOS widget it ports (this repository's ios/), so a change there reruns it.
iosSourceInputs(
    "../ios",
    "ClearlistWidget/ClearlistWidget.swift",
    "ClearlistWidget/ClearlistWidgetViews.swift",
    "ClearlistWidget/SelectListIntent.swift",
    "ClearlistWidget/TripNowNextWidget.swift",
    "Clearlist/UtilitiesAppGroup.swift",
    "ClearlistTests/WidgetVectors.json",
)
