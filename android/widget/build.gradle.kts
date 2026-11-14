plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.widget"
}

dependencies {
    // The lists the widget shows (WidgetLists, over the Room store), a row's tick (CompanionToggles) and the settings.
    implementation(project(":core:data"))
    // What each size shows (WidgetContent), the countdown and the lists as the widget sees them (WidgetSnapshots).
    implementation(project(":core:features-logic"))
    // The SF Symbols' drawables, and the Select List screen's look (Native, as iOS's system configuration screen).
    implementation(project(":core:designsystem"))
    // AppEntry: the app's Activity, not the launcher alias the style picks.
    implementation(project(":core:platform"))
    // Jetpack Glance (PLAN §2.2): the widget's views, its receiver and actions.
    implementation(libs.androidx.glance.appwidget)
    // Each widget's chosen list is kept in Glance's Preferences state (the app's DataStore version, not Glance's older one).
    implementation(libs.androidx.datastore.preferences)
    // The periodic refresh and the redraw at the countdown's next change.
    implementation(libs.androidx.work.runtime)
    // Select List: a Compose screen.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The widget's content checked as Glance composes it (runGlanceAppWidgetUnitTest).
    testImplementation(libs.androidx.glance.appwidget.testing)
    testImplementation(libs.androidx.work.testing)
    // A row's tick over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
}

// WidgetSourcesTest reads the iOS widget it ports (this repository's ios/), so a change there reruns it.
val iosSources = rootProject.layout.projectDirectory.dir("../ios")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include(
                    "ClearlistWidget/ClearlistWidget.swift",
                    "ClearlistWidget/ClearlistWidgetViews.swift",
                    "ClearlistWidget/SelectListIntent.swift",
                    "ClearlistWidget/TripNowNextWidget.swift",
                    "Clearlist/UtilitiesAppGroup.swift",
                )
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
