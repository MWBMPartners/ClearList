import java.util.Properties

plugins {
    id("clearlist.android.application")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
    // Navigation's type-safe routes are @Serializable.
    alias(libs.plugins.kotlin.serialization)
    // Settings ▸ Credits' open-source notices, from the dependency graph.
    alias(libs.plugins.licensee)
}

/**
 * Every library the app ships and its licence, from the dependency graph (M12d): `check` fails on a library whose
 * licence isn't allowed here, and each variant's report is bundled as assets/licenses/libraries.json, which Settings ▸
 * Credits ▸ Open-Source Libraries lists (`OpenSourceNotices`; OpenSourceNoticesTest checks each one's text is bundled).
 */
licensee {
    allow("Apache-2.0")
    // Each with its own notice in :feature:settings' assets/licenses/notices/ (Checker Framework; libyuv in CameraX;
    // Protocol Buffers in DataStore and in Glance).
    allow("MIT")
    allow("BSD-3-Clause")
    allowUrl("https://developer.android.com/studio/terms.html") {
        because("Google Play services and Google ID: the Android Software Development Kit License, linked from Credits")
    }
    allowUrl("https://developers.google.com/ml-kit/terms") {
        because("ML Kit text recognition, on the device: the ML Kit Terms of Service, linked from Credits")
    }
    allowUrl("https://opensource.org/license/mit") {
        because("SLF4J's MIT licence, named by its URL; its notice is bundled")
    }
    bundleAndroidAsset.set(true)
    androidAssetReportPath.set("licenses/libraries.json")
}

/**
 * A sign-in setting (owner decision D4), quoted for BuildConfig: the Gradle property [name] (`-P`, or
 * ~/.gradle/gradle.properties), else the same key in the git-ignored local.properties, else empty. Never committed;
 * empty, the sign-in buttons show and say the provider isn't set up.
 */
fun signInSetting(name: String): String {
    val local = providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.orNull
    val value =
        providers.gradleProperty(name).orNull
            ?: local?.let { text -> Properties().apply { load(text.reader()) }.getProperty(name) }
            ?: ""
    return "\"" + value.trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

/**
 * Push (owner decision D3, docs/PUSH_SETUP.md): with a google-services.json in this folder (git-ignored, supplied per
 * environment) the Google services plugin turns it into Firebase's settings and the app registers for FCM; without one
 * the plugin isn't applied, Firebase never starts, and the app runs with shared-list alerts off, as before.
 */
val pushConfigured =
    layout.projectDirectory
        .file("google-services.json")
        .asFile
        .exists()
if (pushConfigured) apply(plugin = "com.google.gms.google-services")

android {
    namespace = "com.mwbm.clearlist"
    defaultConfig {
        applicationId = "com.mwbm.clearlist"
        // iOS MARKETING_VERSION.
        versionCode = 1
        versionName = "1.0"
        // D4: the Google web OAuth client ID Credential Manager asks for an ID token for (its Android client, this
        // package and signing certificate's SHA-1, must exist in the same Google Cloud project), and the Apple Services
        // ID Supabase's Apple provider signs in with on the web.
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", signInSetting("clearlist.googleWebClientId"))
        buildConfigField("String", "APPLE_SERVICES_ID", signInSetting("clearlist.appleServicesId"))
        // D3: a google-services.json was supplied, so Firebase is configured and FCM can hand over a token.
        buildConfigField("boolean", "PUSH_CONFIGURED", pushConfigured.toString())
    }
    buildFeatures.buildConfig = true
    // Run only by NetworkGuardRobolectricTest, which expects them to fail.
    testOptions.unitTests.all { it.exclude("**/networkguard/fixtures/**") }
}

// OpenSourceNoticesTest checks the typefaces' licences are the files the iOS app bundles (this repository's ios/).
val iosFonts = rootProject.layout.projectDirectory.dir("../ios/Clearlist/Fonts")
// PlayDataSafetyTest reads the Data safety answers (docs/PLAY_DATA_SAFETY.md); WebsiteLinksTest, the website's routes.
val androidDocs = rootProject.layout.projectDirectory.dir("docs")
val website = rootProject.layout.projectDirectory.dir("../web")
tasks.withType<Test>().configureEach {
    inputs
        .files(fileTree(iosFonts) { include("OFL-*.txt") })
        .withPropertyName("iosFontLicences")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.iosFonts", iosFonts.asFile.absolutePath)
    inputs
        .files(androidDocs.file("PLAY_DATA_SAFETY.md"))
        .withPropertyName("dataSafetyAnswers")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.androidDocs", androidDocs.asFile.absolutePath)
    inputs
        .files(website.file("src/App.tsx"), website.file("src/pages/Legal.tsx"))
        .withPropertyName("websiteRoutes")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.web", website.asFile.absolutePath)
}

dependencies {
    // The graph (di/): the database, the stores, the backend clients and the sync engine.
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:data"))
    implementation(project(":core:network"))
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    // Notification channels, due reminders' alarms, asking to post notifications.
    implementation(project(":core:platform"))
    // The Lists tab's first screen, a list pushed over it, and the New List sheet.
    implementation(project(":feature:home"))
    implementation(project(":feature:listdetail"))
    // The barcode scanner's camera binding, which the app's tests replace.
    implementation(project(":feature:barcode"))
    implementation(project(":feature:newlist"))
    // Item Details, a sheet over the list (its view model and photo encoder join the graph).
    implementation(project(":feature:itemdetail"))
    // The Analytics tab, Receipts and a receipt.
    implementation(project(":feature:analytics"))
    // The receipt scanner, opened from Analytics and Receipts.
    implementation(project(":feature:receipts"))
    // The sign-in screen the app opens on, and its sheet.
    implementation(project(":feature:auth"))
    // The name prompt before a join.
    implementation(project(":feature:sharing"))
    // Settings, a sheet over Home.
    implementation(project(":feature:settings"))
    // The home-screen widget and its Select List screen.
    implementation(project(":widget"))
    // The share target: "Add to Clearlist" over the app that shared.
    implementation(project(":feature:share"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    // The shell: two tabs with their own back stacks, view models from Hilt, foreground and background (iOS scenePhase).
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    // Shared-list alerts through FCM (M9g): always compiled in, started only with a google-services.json (D3).
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    testImplementation(libs.androidx.lifecycle.runtime.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    // Supabase over real HTTP for the graph tests that check what is sent (the personal backup).
    testImplementation(libs.okhttp.mockwebserver)
    // The guard's own test here (every module's tests run with it).
    testImplementation(project(":testing:network-guard"))
    // A widget placed on Robolectric's launcher, run by Glance's sessions on a test WorkManager.
    testImplementation(libs.androidx.glance.appwidget)
    testImplementation(libs.androidx.work.testing)
}
