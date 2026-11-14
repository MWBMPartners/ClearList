plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.trip"
}

dependencies {
    // The tree and item stores, the trip repository, the weather and place services and the sync engine the screens subscribe to.
    implementation(project(":core:data"))
    // TripText, TripPlanEdits, Reflow and the other rules behind the screens.
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    // The weather strip and day sheet, the menus and Find a Place, from the list screen (M4).
    implementation(project(":feature:listdetail"))
    // Item Details, opened by a plan's tap.
    implementation(project(":feature:itemdetail"))
    // ExportFiles, ExportedFile and the share intent: the calendar file is written and shared as the CSV exports are.
    implementation(project(":feature:analytics"))
    // Share List (on the trip's root) and the activity feed.
    implementation(project(":feature:sharing"))
    implementation(project(":core:platform"))
    // The camera and PDF helpers, and the photo loader, behind Import Booking's Scan Ticket, Choose Photo and Choose PDF.
    implementation(project(":feature:receipts"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The Day map's tiles and pins (M9a): MapLibre drawing OpenFreeMap's vector tiles. Tests draw RouteSchematic instead.
    implementation(libs.maplibre.android)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(project(":core:catalog"))
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
}

// TripSourcesTest reads the Swift the trip screens' words and identifiers come from: a change there reruns it.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include(
                    "ViewsTrip*.swift",
                    "ViewsStop*.swift",
                    "ViewsPlanCard.swift",
                    "ViewsAddToTripSheet.swift",
                    "UtilitiesTripText.swift",
                    "ServicesTripSeed.swift",
                    "ViewsComponentsListKinds.swift",
                    "ViewsTravelGap.swift",
                    "UtilitiesTravel.swift",
                    "ViewsSettingsView.swift",
                    // Now and next (M9a): the "Know when to leave" card, the leave reminders' words and the day link's key.
                    "ViewsLeavePromptCard.swift",
                    // The Day map (M9a): its sheet's words and identifiers, and the pure rules' words.
                    "ViewsDayMapSheet.swift",
                    "UtilitiesDayMap.swift",
                    // Optimise Day (M9a): its sheet's words and identifiers, the runner, quota and the words (OptimiseText).
                    "ViewsOptimiseDaySheet.swift",
                    "ServicesDayOptimise.swift",
                    "UtilitiesDayOptimise.swift",
                    "ServicesNowNext.swift",
                    "UtilitiesNowNext.swift",
                    "ViewsBooking*.swift",
                    "ServicesBookingImportService.swift",
                    // The zone note, the weather's retention and the calendar export (M9b).
                    "UtilitiesTripZone.swift",
                    "UtilitiesWeather.swift",
                    "ServicesWeatherService.swift",
                    "ViewsPlanDetailsSection.swift",
                    "ViewsWeatherStrip.swift",
                    "ServicesTripCalendarExport.swift",
                    // The trips' bill rules and the move-out refusal's words (seams review S1, S3).
                    "UtilitiesTripBills.swift",
                    "ServicesSharedListSyncEngine.swift",
                    // The ideas board's votes (M9c §A6): the order's call and the vote button's words.
                    "ServicesTripPlanEdits.swift",
                    "UtilitiesPlanVotes.swift",
                )
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // TravelSourcesTest also reads Settings' strings and the travel rules' words.
    inputs
        .files(
            rootProject.layout.projectDirectory.file("feature/settings/src/main/res/values/strings.xml"),
            rootProject.layout.projectDirectory.file(
                "core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/TravelLogic.kt",
            ),
        ).withPropertyName("travelWords")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
