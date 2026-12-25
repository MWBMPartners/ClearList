import java.util.Properties

plugins {
    id("clearlist.android.application")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
    // Fails assembleRelease/bundleRelease when R8 broke something the app reaches by name (M14c).
    id("clearlist.android.r8check")
    // The baseline profile :baselineprofile generates on a device, shipped with the release (M14c, docs/PERFORMANCE.md).
    id("androidx.baselineprofile")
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
    // MapLibre Native and its gestures library (the Day map, M9a), each with its own notice in :feature:settings' assets/licenses/notices/.
    allow("BSD-2-Clause")
    allowUrl("https://developer.android.com/studio/terms.html") {
        because("Google Play services and Google ID: the Android Software Development Kit License, linked from Credits")
    }
    allowUrl("https://developers.google.com/ml-kit/terms") {
        because("ML Kit text recognition, on the device: the ML Kit Terms of Service, linked from Credits")
    }
    bundleAndroidAsset.set(true)
    androidAssetReportPath.set("licenses/libraries.json")
}

/**
 * A sign-in setting (owner decision D4), quoted for BuildConfig: the Gradle property [name] (`-P`, or
 * ~/.gradle/gradle.properties), else the same key in the git-ignored local.properties, else empty. Never committed;
 * empty, the sign-in button shows and says Google sign-in isn't set up.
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

/**
 * The local-only fallback for running a release build on a device (M14c): `-Pclearlist.debugSignedRelease=true` signs
 * `release` with the debug keystore. Off by default, so `assembleRelease` makes an unsigned APK; never set in CI.
 */
val debugSignedRelease = providers.gradleProperty("clearlist.debugSignedRelease").orNull == "true"

/** The build types androidx.baselineprofile adds beside release. */
val baselineProfileBuildTypes = setOf("nonMinifiedRelease", "benchmarkRelease")

baselineProfile {
    // Generated on a device and committed (app/src/release/generated/baselineProfiles/), never during a build: a
    // release builds anywhere, with the last profile generated.
    automaticGenerationDuringBuild = false
    // The start-up profile's classes first in the dex, so a cold start reads fewer pages.
    dexLayoutOptimization = true
}

android {
    namespace = "com.mwbm.clearlist"
    defaultConfig {
        applicationId = "ltd.mwbmpartners.clearlist"
        // The version name and code come from ../version.properties (the application convention plugin).
        // D4: the Google web OAuth client ID Credential Manager asks for an ID token for (its Android client, this
        // package and signing certificate's SHA-1, must exist in the same Google Cloud project). Google is Android's
        // only sign-in (owner decision, 2026-11-06: no Sign in with Apple on Android).
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", signInSetting("clearlist.googleWebClientId"))
        // D3: a google-services.json was supplied, so Firebase is configured and FCM can hand over a token.
        buildConfigField("boolean", "PUSH_CONFIGURED", pushConfigured.toString())
        // Child accounts on a standalone watch (docs/widgets/DESIGN.md §13) wait on the owner: while false, the share sheet has no
        // "Code for a Watch". It flips with the watch apps' own switches, and with the server's (clearlist_watch_settings.standalone).
        buildConfigField("boolean", "WATCH_STANDALONE", "false")
        // ClearList V2 is offered in debug builds, and in the builds made for Play's internal testing
        // (`-Pclearlist.v2Offered=true`, which only scripts/play-testing.sh passes). Never for a public release.
        val v2Offered = providers.gradleProperty("clearlist.v2Offered").orNull == "true"
        buildConfigField("boolean", "V2_OFFERED", v2Offered.toString())
    }
    buildFeatures.buildConfig = true
    androidResources {
        // M14b: the app is written in English only, as iOS is (knownRegions `en` and `Base`; AppLocale.LANGUAGES), so
        // the libraries' own translations stay out: a German phone sees English throughout, Material's and Compose's
        // words included, as an iPhone shows an app written in English. No `localeConfig`: with one language iOS
        // offers no language choice, and Android 13's per-app language list would offer only English
        // (AppLanguagesTest). Debug builds add their pseudo-locales below.
        localeFilters += "en"
    }
    // Run only by NetworkGuardRobolectricTest, which expects them to fail.
    testOptions.unitTests.all { it.exclude("**/networkguard/fixtures/**") }
    buildTypes {
        // M14c: R8 shrinks, optimises and obfuscates the release app, and drops unused resources. proguard-rules.pro
        // has the app's own keep rules; verifyReleaseR8Keeps (clearlist.android.r8check) checks they held.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Real signing is Play App Signing with the owner's upload key (D7, M14e). Without a key the release APK
            // is unsigned (app-release-unsigned.apk) and can't be installed. For a local smoke run on a device or the
            // emulator only, -Pclearlist.debugSignedRelease=true signs it with this machine's debug key: never upload
            // such a build, Play refuses debug-signed apps anyway.
            if (debugSignedRelease) signingConfig = signingConfigs.getByName("debug")
        }
        // The baseline-profile plugin's copies of release, which only ever run on a device or the emulator (the
        // profile's generation, the benchmarks): signed with the debug key so they install.
        matching { it.name in baselineProfileBuildTypes }.configureEach { signingConfig = signingConfigs.getByName("debug") }
    }
}

// The pseudo-locales debug builds make (AndroidConventions) pass the filter in debug only: ar-XB's keeps the libraries'
// Arabic, which release builds leave out.
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.androidResources.localeFilters.addAll("en-rXA", "ar-rXB")
    }
}

// OpenSourceNoticesTest checks the typefaces' licences are the files the iOS app bundles (this repository's ios/).
val iosFonts = rootProject.layout.projectDirectory.dir("../ios/Clearlist/Fonts")
// PlayDataSafetyTest reads the Data safety answers (docs/PLAY_DATA_SAFETY.md); WebsiteLinksTest, the website's routes.
val androidDocs = rootProject.layout.projectDirectory.dir("docs")
val website = rootProject.layout.projectDirectory.dir("../web")
val iosProject = rootProject.layout.projectDirectory.dir("../ios/Clearlist.xcodeproj")
val iosSources = rootProject.layout.projectDirectory.dir("../ios")

// The iOS targets whose Swift and Info.plist the string audit reads.
val iosTargets = listOf("Clearlist", "ClearlistShare", "ClearlistWidget", "ClearlistWatch Watch App")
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
    // AppLanguagesTest reads iOS's languages; StringResourcesTest every module's strings and the Swift they come from.
    inputs
        .files(iosProject.file("project.pbxproj"))
        .withPropertyName("iosProject")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.iosProject", iosProject.asFile.absolutePath)
    inputs
        .files(
            fileTree(iosSources) {
                for (target in iosTargets) {
                    include("$target/**/*.swift", "$target/**/*.plist")
                }
            },
        ).withPropertyName("iosSwiftSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.iosSources", iosSources.asFile.absolutePath)
    // TripVectorsSourcesTest: iOS's trip vectors and the copy :core:features-logic's TripTimeTest, ReflowTest and PlanTextParserTest read.
    inputs
        .files(
            iosSources.file("ClearlistTests/TripVectors.json"),
            rootProject.layout.projectDirectory.file(
                "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/TripVectors.kt",
            ),
        ).withPropertyName("tripVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // TravelVectorsSourcesTest (M6): iOS's travel vectors and the copy :core:features-logic's TravelLogicTest reads.
    inputs
        .files(
            iosSources.file("ClearlistTests/TravelVectors.json"),
            rootProject.layout.projectDirectory.file(
                "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/TravelVectors.kt",
            ),
        ).withPropertyName("travelVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // BillVectorsSourcesTest: iOS's bill maths vectors and the copy :core:features-logic's BillMathTest reads.
    inputs
        .files(
            iosSources.file("ClearlistTests/BillVectors.json"),
            rootProject.layout.projectDirectory.file(
                "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/BillVectors.kt",
            ),
        ).withPropertyName("billVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // M9VectorsSourcesTest: iOS's M9 vectors and the copies :core:features-logic's tests read (a file not written yet is
    // tracked as missing).
    inputs
        .files(
            listOf("NowNext", "DayMap", "Optimise").flatMap { name ->
                listOf(
                    iosSources.file("ClearlistTests/${name}Vectors.json"),
                    rootProject.layout.projectDirectory.file(
                        "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/${name}Vectors.kt",
                    ),
                )
            },
        ).withPropertyName("m9Vectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // BalanceVectorsSourcesTest (M8): iOS's balance vectors and the copy :core:features-logic's BalanceMathTest, FxTest,
    // PaymentLinkTest, RecurrenceTest and QuickExpenseTest read. (BalanceTextSourcesTest's Swift is in iosSwiftSources.)
    inputs
        .files(
            iosSources.file("ClearlistTests/BalanceVectors.json"),
            rootProject.layout.projectDirectory.file(
                "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/BalanceVectors.kt",
            ),
        ).withPropertyName("balanceVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // PlanVoteVectorsSourcesTest (M9.4): iOS's idea order vectors and the copy :core:features-logic's PlanVotesTest reads.
    inputs
        .files(
            iosSources.file("ClearlistTests/IdeaOrderVectors.json"),
            rootProject.layout.projectDirectory.file(
                "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/IdeaOrderVectors.kt",
            ),
        ).withPropertyName("ideaOrderVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(
            fileTree(rootProject.layout.projectDirectory) {
                include("**/src/main/res/values/strings*.xml")
                exclude("**/build/**")
            },
        ).withPropertyName("stringResources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.androidRoot", rootProject.layout.projectDirectory.asFile.absolutePath)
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
    // Cooking and Cooking together (ClearList V2), drawn over the shell.
    implementation(project(":feature:cooking"))
    implementation(project(":feature:trip"))
    // The barcode scanner's camera binding, which the app's tests replace.
    implementation(project(":feature:barcode"))
    implementation(project(":feature:newlist"))
    // Item Details, a sheet over the list (its view model and photo encoder join the graph).
    implementation(project(":feature:itemdetail"))
    // The Analytics tab, Receipts and a receipt.
    implementation(project(":feature:analytics"))
    // The receipt scanner, opened from Analytics and Receipts.
    implementation(project(":feature:receipts"))
    implementation(project(":feature:bills"))
    // The sign-in screen the app opens on, and its sheet.
    implementation(project(":feature:auth"))
    // The name prompt before a join.
    implementation(project(":feature:sharing"))
    implementation(project(":feature:groups"))
    // Settings, a sheet over Home.
    implementation(project(":feature:settings"))
    // The home-screen widget and its Select List screen.
    implementation(project(":widget"))
    // The share target: "Add to Clearlist" over the app that shared.
    implementation(project(":feature:share"))
    implementation(project(":feature:inbox"))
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
    // The Wear OS companion (M13d): the Data Layer to the watch app (`:wear`).
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)

    // Installs the baseline profile where Play doesn't (a sideloaded APK, older Play Store), and the profile itself.
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))
    testImplementation(libs.androidx.lifecycle.runtime.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // The Accessibility Test Framework's checks over the main screens (M14a, AccessibilityScreensTest).
    testImplementation(libs.androidx.compose.ui.test.junit4.accessibility)
    testImplementation(libs.kotlinx.coroutines.test)
    // Supabase over real HTTP for the graph tests that check what is sent (the personal backup).
    testImplementation(libs.okhttp.mockwebserver)
    // The guard's own test here (every module's tests run with it).
    testImplementation(project(":testing:network-guard"))
    // IosSources, for the source-pin tests.
    testImplementation(project(":testing:ios-sources"))
    // A widget placed on Robolectric's launcher, run by Glance's sessions on a test WorkManager.
    testImplementation(libs.androidx.glance.appwidget)
    testImplementation(libs.androidx.work.testing)
    // Location access, positions and geofences a test sets, in place of Play services (TestLocationModule).
    testImplementation(testFixtures(project(":core:data")))
}
