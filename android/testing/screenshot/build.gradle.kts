plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
}

android {
    namespace = "com.mwbm.clearlist.testing.screenshot"
}

// Test code only, on every Robolectric test's classpath (`clearlist.android.roborazzi` puts it there): what every
// screenshot test captures through, the main looper run with a deadline (MainLooper), and the configuration every
// Robolectric test starts from (ClearlistRobolectricConfig, through META-INF/services: one cursor window filled at a
// time, SerializedSQLiteConnection). Nothing in an app depends on it.
dependencies {
    api(libs.androidx.compose.ui.test.junit4)
    api(libs.roborazzi)
    api(libs.roborazzi.compose)
    implementation(libs.robolectric)
}
