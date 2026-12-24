plugins {
    id("clearlist.kotlin.library")
    // CookSession's payload, and the session kept on the device.
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    api(project(":core:catalog"))
    // AI trip suggestions' wire values and words (TripAiPlacement reads TripAiState and TripAiText; AI trips A2).
    api(project(":core:network"))
    api(project(":core:wear"))
    // WeatherRequest builds the weather function's JSON bodies (holiday plan M4), which :core:data sends.
    api(libs.kotlinx.serialization.json)
    implementation(libs.zxing.core)
}

dependencies {
    // IosSources, for the tests that read the iOS app's shared vectors (TripAiSnapshotTest).
    testImplementation(project(":testing:ios-sources"))
}

// TripAiSnapshotTest reads ios/ClearlistTests/TripAISnapshotVectors.json itself, so an edit there fails it here and reruns it.
val iosVectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/TripAISnapshotVectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(iosVectors).withPropertyName("tripAiSnapshotVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// PhotoRedactionTest reads the server's redaction vectors (supabase/tests/redact-plan-vectors.json): an edit there reruns it.
val redactionVectors = rootProject.layout.projectDirectory.file("../supabase/tests/redact-plan-vectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(redactionVectors).withPropertyName("redactPlanVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// StayVectorsTest, BookingShapeVectorsTest and DestinationVectorsTest read the iOS tree's vectors: an edit there reruns them.
listOf("StayVectors", "StayDraftVectors", "BookingShapeVectors", "DestinationVectors", "ListTidyVectors").forEach { name ->
    val vectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/$name.json")
    tasks.withType<Test>().configureEach {
        inputs.file(vectors).withPropertyName(name).withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

// The rules for things of any kind (ItemFactsVectorsTest and the tests beside it) run iOS's vectors: an edit there reruns them.
val universalVectors =
    rootProject.layout.projectDirectory.files(
        "../ios/ClearlistTests/ItemFactsVectors.json",
        "../ios/ClearlistTests/ItemDatesVectors.json",
        "../ios/ClearlistTests/ListPurposeVectors.json",
        "../ios/ClearlistTests/ListMenuVectors.json",
        "../ios/ClearlistTests/SensitiveWordsVectors.json",
        "../ios/ClearlistTests/PlaceMatchVectors.json",
        "../ios/ClearlistTests/ItemDetailsVectors.json",
        "../ios/ClearlistTests/TextBlocksVectors.json",
    )
tasks.withType<Test>().configureEach {
    inputs.files(universalVectors).withPropertyName("universalVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// RecipeVectorsTest and CookPlanVectorsTest run iOS's recipe and cooking vectors (ClearList V2 Phase 6): an edit there reruns them.
val recipeVectors =
    rootProject.layout.projectDirectory.files(
        "../ios/ClearlistTests/RecipeVectors.json",
        "../ios/ClearlistTests/CookPlanVectors.json",
    )
tasks.withType<Test>().configureEach {
    inputs.files(recipeVectors).withPropertyName("recipeVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// RecipeDocumentVectorsTest, MealShoppingVectorsTest and RecipeScreensTest run iOS's recipe document, shopping and text vectors: an edit there reruns them.
val recipeDocumentVectors =
    rootProject.layout.projectDirectory.files(
        "../ios/ClearlistTests/RecipeDocumentVectors.json",
        "../ios/ClearlistTests/MealShoppingVectors.json",
        "../ios/ClearlistTests/RecipeTextVectors.json",
    )
tasks.withType<Test>().configureEach {
    inputs.files(recipeDocumentVectors).withPropertyName("recipeDocumentVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// StepOrderVectorsTest and PantryVectorsTest run iOS's step order and pantry vectors: an edit there reruns them.
val stepAndPantryVectors =
    rootProject.layout.projectDirectory.files(
        "../ios/ClearlistTests/StepOrderVectors.json",
        "../ios/ClearlistTests/PantryVectors.json",
    )
tasks.withType<Test>().configureEach {
    inputs.files(stepAndPantryVectors).withPropertyName("stepAndPantryVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// TripToolsVectorsTest runs iOS's trip copy, trip hub, booking change and booking plan vectors: an edit there reruns it.
val tripToolsVectors =
    rootProject.layout.projectDirectory.files(
        "../ios/ClearlistTests/TripCopyVectors.json",
        "../ios/ClearlistTests/TripHubVectors.json",
        "../ios/ClearlistTests/BookingChangeVectors.json",
        "../ios/ClearlistTests/BookingPlanVectors.json",
    )
tasks.withType<Test>().configureEach {
    inputs.files(tripToolsVectors).withPropertyName("tripToolsVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// AttentionInvitesTest and SavedPlacesTest run iOS's vectors: an edit there reruns them.
val attentionAndPlaceVectors =
    rootProject.layout.projectDirectory.files(
        "../ios/ClearlistTests/AttentionInviteVectors.json",
        "../ios/ClearlistTests/SavedPlaceVectors.json",
    )
tasks.withType<Test>().configureEach {
    inputs.files(attentionAndPlaceVectors).withPropertyName("attentionAndPlaceVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// NativeCommandVectorsTest runs iOS's vectors for the commands understood with no model: an edit there reruns it.
val commandVectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/NativeCommandVectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(commandVectors).withPropertyName("nativeCommandVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// ParityRunTest answers ios/scripts/parity/run.sh's inputs only when these name its directories; else it does nothing.
listOf("parity.in", "parity.out").forEach { name ->
    System.getProperty(name)?.let { path ->
        tasks.withType<Test>().configureEach {
            systemProperty(name, path)
            outputs.upToDateWhen { false }
        }
    }
}

// AskContextVectorsTest runs iOS's vectors for what goes with a question to Ask ClearList: an edit there reruns it.
val askVectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/AskContextVectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(askVectors).withPropertyName("askContextVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// ProjectVectorsTest runs iOS's vectors for what a project says about itself: an edit there reruns it.
val projectVectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/ProjectVectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(projectVectors).withPropertyName("projectVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// HomeFeedVectorsTest runs iOS's Home feed, likely-low and tab routing vectors (ClearList V2 Phase 1): an edit there reruns it.
val homeFeedVectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/HomeFeedVectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(homeFeedVectors).withPropertyName("homeFeedVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// AskExtrasVectorsTest and DinnerPlanVectorsTest run iOS's Ask and Review Project vectors (V2 G4, G5): an edit there reruns them.
listOf("AskExtrasVectors", "DinnerPlanVectors").forEach { name ->
    val vectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/$name.json")
    tasks.withType<Test>().configureEach {
        inputs.file(vectors).withPropertyName(name).withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

// ListAccessTest holds SensitiveWords to iOS's vectors: an edit there reruns it.
val sensitiveVectors =
    rootProject.layout.projectDirectory.files(
        "../ios/ClearlistTests/SensitiveWordsVectors.json",
        "../ios/ClearlistTests/ListAccessVectors.json",
        "../supabase/tests/list-matter-vectors.json",
    )
tasks.withType<Test>().configureEach {
    inputs.files(sensitiveVectors).withPropertyName("listAccessVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// CalendarClashVectorsTest runs iOS's calendar clash vectors: an edit there reruns it.
val calendarClashVectors = rootProject.layout.projectDirectory.file("../ios/ClearlistTests/CalendarClashVectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(calendarClashVectors).withPropertyName("calendarClashVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}
