plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
}

android {
    namespace = "com.mwbm.clearlist.testing.screenshot"
}

// Test code only: what every screenshot test captures through (`clearlist.android.roborazzi` puts it on their test
// classpath). Nothing in an app depends on it.
dependencies {
    api(libs.androidx.compose.ui.test.junit4)
    api(libs.roborazzi)
    api(libs.roborazzi.compose)
}
