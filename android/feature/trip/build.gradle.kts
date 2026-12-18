plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.trip"
}

dependencies {
    // TripText, TripPlanEdits, Reflow and the other rules behind the screens.
    implementation(project(":core:features-logic"))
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
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The Day map's tiles and pins (M9a): MapLibre drawing OpenFreeMap's vector tiles. Tests draw RouteSchematic instead.
    implementation(libs.maplibre.android)
    testImplementation(libs.turbine)
    testImplementation(project(":core:catalog"))
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
    // InMemoryStore and FakeBackend (the surfaces test applies accepted drafts), TripAiFixtures (its AI states).
    testImplementation(testFixtures(project(":core:data")))
    testImplementation(testFixtures(project(":core:network")))
}

// TripSourcesTest reads the Swift the trip screens' words and identifiers come from: a change there reruns it.
iosSourceInputs(
    "../ios/Clearlist",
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
    // AI trip suggestions on the trip screens (AI trips A2): the card's words and identifiers, the placement's rules, the edit form.
    "UtilitiesTripAI*.swift",
    // The Suggest Itinerary sheet (AI trips A3): its state machine, steps and words.
    "ServicesTripAISheetModel.swift",
)

tasks.withType<Test>().configureEach {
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
