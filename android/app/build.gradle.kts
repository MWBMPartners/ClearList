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
    // The graph (di/): the database, the stores, the backend clients and the sync engine.
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:data"))
    implementation(project(":core:network"))
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
