plugins {
    id("clearlist.android.application")
    id("clearlist.android.compose")
    id("clearlist.android.roborazzi")
    // The libraries the watch app ships and their licences, checked as the phone app's are.
    alias(libs.plugins.licensee)
}

licensee {
    allow("Apache-2.0")
    allow("MIT")
    allow("BSD-3-Clause")
    allowUrl("https://developer.android.com/studio/terms.html") {
        because("Google Play services' Wearable (the Data Layer): the Android Software Development Kit License")
    }
}

/**
 * The Wear OS app and its Tile (M13d; iOS's `ClearlistWatch Watch App`). It's the phone app's companion: the same
 * applicationId, as Play requires for a watch app released with its phone app (on the Wear OS form factor's own
 * release track), and the same signing key, which the Data Layer needs before the two can talk.
 */
android {
    namespace = "com.mwbm.clearlist.wear"
    defaultConfig {
        applicationId = "com.mwbm.clearlist"
        // Wear OS 3 and later (the Data Layer, Compose for Wear OS Material 3 and Tiles all run there).
        minSdk = 30
        // Not the phone app's: every APK of one Play app needs its own version code (M14e).
        versionCode = 1_000_001
        versionName = "1.0"
    }
}

dependencies {
    // The lists, the queued ticks, the phone's answers (the Data Layer's wire format) and the watch's queue.
    implementation(project(":core:wear"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    // Compose for Wear OS (PLAN §2.2): Material 3, and swipe-to-dismiss navigation.
    implementation(libs.androidx.wear.compose.material3)
    implementation(libs.androidx.wear.compose.foundation)
    implementation(libs.androidx.wear.compose.navigation)
    debugImplementation(libs.androidx.wear.compose.ui.tooling)
    // The Tile.
    implementation(libs.androidx.wear.tiles)
    implementation(libs.androidx.wear.protolayout)
    implementation(libs.androidx.wear.protolayout.material3)
    implementation(libs.androidx.wear.protolayout.expression)
    implementation(libs.androidx.concurrent.futures.ktx)
    // The Data Layer (iOS WatchConnectivity).
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)
    testImplementation(libs.robolectric)
    // InMemoryBlobStore.
    testImplementation(testFixtures(project(":core:wear")))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The Tile as Wear OS asks for it, and drawn as a watch draws it: the renderer's own resources reach the unit
    // tests only from the debug build (as Compose's test manifest does), never a release.
    testImplementation(libs.androidx.wear.tiles.testing)
    debugImplementation(libs.androidx.wear.tiles.renderer)
}
