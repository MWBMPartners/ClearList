plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.shopping"
}

dependencies {
    // The list store and repository shopping writes through, purchase history, the learned routes, the sync engine
    // (realtime and shopping presence), "Tell everyone" (ListAlerts) and the settings (Keep Screen On, the currency).
    implementation(project(":core:data"))
    // What the screen shows (ShoppingModeContent), the route (ShoppingItemOrdering) and Finish's rules (ShoppingTrip).
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    // The trip's ongoing notification asks once for permission to post (AskForNotifications).
    implementation(project(":core:platform"))
    // The summary's Scan Receipt: the receipt scanner for the list, then Finish.
    implementation(project(":feature:receipts"))
    implementation(libs.androidx.compose.foundation)
    // Touch feedback (ripple).
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The cover's window: its bars' icons (WindowCompat).
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
}

// ShoppingSourcesTest reads the iOS views shopping ports (this repository's ios/), so a change there reruns it.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include(
                    "ViewsShoppingModeView.swift",
                    "ViewsCombineShoppingSheet.swift",
                    "ViewsCombinedShoppingModeView.swift",
                    "ModelsCombinedSession.swift",
                    "ViewsComponentsVerticalBars.swift",
                )
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
