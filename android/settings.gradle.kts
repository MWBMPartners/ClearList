pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Only Google's own artifacts come from Google Maven, so other lookups never wait on it.
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
                // Published to Maven Central only: ZXing, and Tink with its dependencies.
                excludeGroup("com.google.zxing")
                excludeGroup("com.google.crypto.tink")
                excludeGroup("com.google.code.gson")
                excludeGroup("com.google.code.findbugs")
                excludeGroup("com.google.errorprone")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "clearlist-android"

// Pure Kotlin/JVM modules: always built, no Android SDK needed (PLAN.md §2.1).
include(
    ":core:model",
    ":core:common",
    ":core:catalog",
    ":core:sync",
    ":core:network",
    ":core:data",
    ":core:features-logic",
    // What the phone and the watch say to each other (the Wear OS Data Layer's snapshot, ticks and queue).
    ":core:wear",
    // On every module's test runtime: no test may reach a real server.
    ":testing:network-guard",
    // Where the iOS sources are and the Android strings, for the source-pin tests that read both.
    ":testing:ios-sources",
)

// Android modules join the build only where an SDK exists, so `./gradlew check`
// works everywhere. Pass -Pclearlist.android=true to force them on.
val androidSdkAvailable = providers.gradleProperty("clearlist.android").orNull == "true" ||
    providers.environmentVariable("ANDROID_HOME").isPresent ||
    providers.environmentVariable("ANDROID_SDK_ROOT").isPresent ||
    file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
if (androidSdkAvailable) {
    include(
        ":core:database",
        ":core:datastore",
        ":core:designsystem",
        // Notifications, their channels and the alarms due reminders fire by.
        ":core:platform",
        ":feature:home",
        ":feature:listdetail",
        // Trips: the overview, a stop's agenda, a day and Stop Details (holiday plan M5, iOS ViewsTrip*.swift).
        ":feature:trip",
        // Bills: scan and split (holiday plan M7, iOS ViewsBill*.swift).
        ":feature:bills",
        // ClearList V2's cooking: Start Cooking and Cooking together (iOS ViewsCooking*.swift).
        ":feature:cooking",
        ":feature:newlist",
        ":feature:sharing",
        // List groups, List Rules, pending ticks and the history of removed items (docs/groups/DESIGN.md §5.3).
        ":feature:groups",
        ":feature:itemdetail",
        ":feature:shopping",
        ":feature:analytics",
        ":feature:receipts",
        // The add bar's barcode scanner (CameraX and ML Kit), with Open Food Facts' product for the code.
        ":feature:barcode",
        ":feature:auth",
        ":feature:settings",
        // The share target (iOS ClearlistShare): text and links shared from other apps.
        ":feature:share",
        // The Smart Inbox's review sheet (iOS ViewsInboxSheet.swift, ViewsInboxRow.swift).
        ":feature:inbox",
        // The home-screen widget (Glance) and its Select List screen.
        ":widget",
        ":app",
        // The Wear OS app and its Tile (iOS's Watch app), the phone app's companion.
        ":wear",
        // The JVM modules on Android: their sources under lint at the app's minSdk, and their tests on ART.
        ":compat:lint",
        ":compat:device",
        // What every screenshot test captures through (test code only).
        ":testing:screenshot",
        // The app's baseline profile and start-up benchmarks, run on a device (docs/PERFORMANCE.md).
        ":baselineprofile",
    )
}
