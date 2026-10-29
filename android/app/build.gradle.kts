plugins {
    id("clearlist.android.application")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
    // Navigation's type-safe routes are @Serializable.
    alias(libs.plugins.kotlin.serialization)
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
    // The Lists tab's first screen, a list pushed over it, and the New List sheet.
    implementation(project(":feature:home"))
    implementation(project(":feature:listdetail"))
    implementation(project(":feature:newlist"))
    // Item Details, a sheet over the list (its view model and photo encoder join the graph).
    implementation(project(":feature:itemdetail"))
    // The Analytics tab, Receipts and a receipt.
    implementation(project(":feature:analytics"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    // The shell: two tabs with their own back stacks, view models from Hilt, foreground and background (iOS scenePhase).
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    testImplementation(libs.androidx.lifecycle.runtime.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
