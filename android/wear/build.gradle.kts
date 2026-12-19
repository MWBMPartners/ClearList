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
        because("Google Play services' Wearable (the Data Layer) and Google ID: the Android Software Development Kit License")
    }
}

// The standalone watch's switch (docs/widgets/DESIGN.md W42, §13): off, a watch with no phone shows "Open ClearList on your phone to
// sync", the manifest says `standalone = false` and asks for no network permission. The owner's answer on child accounts (UK GDPR
// Article 8) decides it; `-Pclearlist.watchStandalone=true` builds the other way. `BuildConfig.WATCH_STANDALONE`, the manifest flag
// and the permission all come from this one value.
val watchStandalone =
    providers
        .gradleProperty("clearlist.watchStandalone")
        .map { it.toBoolean() }
        .orElse(false)
        .get()

fun googleWebClientId(): String {
    val local = providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.orNull
    val fromLocal =
        local
            ?.lineSequence()
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("clearlist.googleWebClientId=") }
            ?.substringAfter('=')
            ?.trim()
    return (providers.gradleProperty("clearlist.googleWebClientId").orNull ?: fromLocal).orEmpty()
}

/**
 * The Wear OS app and its Tile (M13d; iOS's `ClearlistWatch Watch App`). It's the phone app's companion: the same
 * applicationId, as Play requires for a watch app released with its phone app (on the Wear OS form factor's own
 * release track), and the same signing key, which the Data Layer needs before the two can talk.
 */
android {
    namespace = "com.mwbm.clearlist.wear"
    buildFeatures.buildConfig = true
    defaultConfig {
        buildConfigField("boolean", "WATCH_STANDALONE", watchStandalone.toString())
        // The phone app's Google web client (owner decision D4): `-Pclearlist.googleWebClientId`, else local.properties, else empty,
        // and then "Sign in with Google" says it isn't set up. Never committed.
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"" + googleWebClientId() + "\"")
        manifestPlaceholders["watchStandalone"] = watchStandalone.toString()
        // A manifest can't hold an `if`: while the switch is off the line asks for a normal permission the app already lives with.
        manifestPlaceholders["watchNetworkPermission"] =
            if (watchStandalone) "android.permission.INTERNET" else "android.permission.ACCESS_NETWORK_STATE"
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
    // Add Item: voice, keyboard and handwriting through the system's input (RemoteInputIntentHelper).
    implementation(libs.androidx.wear.input)
    // Complications (W40): SuspendingComplicationDataSourceService.
    implementation(libs.androidx.wear.watchface.complications.data.source.ktx)
    // Standalone sign-in (W42): Credential Manager and Google's ID token option, as the phone app signs in.
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.robolectric)
    // InMemoryBlobStore.
    testImplementation(testFixtures(project(":core:wear")))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The Tile as Wear OS asks for it, and drawn as a watch draws it: the renderer's own resources reach the unit
    // tests only from the debug build (as Compose's test manifest does), never a release.
    testImplementation(libs.androidx.wear.tiles.testing)
    // A tapped chip's `lastClickableId`, which the Tiles test client can only be given as a proto State.
    testImplementation(libs.androidx.wear.protolayout.proto)
    // Complications drawn as a watch face draws them (ComplicationDrawable), for their goldens.
    debugImplementation(libs.androidx.wear.watchface.complications.rendering)
    debugImplementation(libs.androidx.wear.tiles.renderer)
}

// WatchLauncherIconTest reads the phone app's launcher resources and compares the copies byte for byte: an edit there reruns it.
val phoneLauncherResources = rootProject.layout.projectDirectory.dir("app/src/main/res")
tasks.withType<Test>().configureEach {
    inputs
        .files(fileTree(phoneLauncherResources) { include("**/ic_launcher_*") })
        .withPropertyName("phoneLauncherResources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// The watch's Robolectric and screenshot tests share one JVM; with the v2 screens, tiles and complications it needs more than the default heap.
tasks.withType<Test>().configureEach { maxHeapSize = "3g" }
