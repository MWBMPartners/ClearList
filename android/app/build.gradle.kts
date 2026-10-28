plugins {
    id("clearlist.android.application")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
}

android {
    namespace = "com.mwbm.clearlist"
    defaultConfig {
        applicationId = "com.mwbm.clearlist"
        // iOS MARKETING_VERSION.
        versionCode = 1
        versionName = "1.0"
    }
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
