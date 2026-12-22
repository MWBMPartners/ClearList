plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
    // The in-memory store and scripted backend, shared with `:core:database`'s tests of the engine over Room.
    `java-test-fixtures`
}

dependencies {
    api(project(":core:sync"))
    api(project(":core:network"))
    // The rules the repositories write by (add, reorder, emoji memory), and the types the stores hold (PurchaseRecord, LearnedStoreLayout).
    api(project(":core:features-logic"))
    // The watch's snapshot, ticks and answers (WatchCompanion).
    api(project(":core:wear"))
    // The in-memory session, invite-token and API-key stores, and the watch's in-memory blob store, its tests sign in with.
    testImplementation(testFixtures(project(":core:network")))
    testImplementation(testFixtures(project(":core:wear")))
    // IosSources, for the source-pin tests.
    testImplementation(project(":testing:ios-sources"))
    testImplementation(libs.kotlinx.coroutines.test)
    // The receipt scanner's AI read (ClaudeReceiptService) over real HTTP.
    testImplementation(libs.okhttp.mockwebserver)
}

// IosSettingsSourcesTest reads the iOS app's Swift files (this repository's ios/), so a key iOS adds fails it here.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(fileTree(iosSources) { include("*.swift") })
        .withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.iosSources", iosSources.asFile.absolutePath)
}

// InboxContractVectorTest reads the shared vectors from the backend's tests folder (never a copy), so an edit there reruns it.
val inboxVectors = rootProject.layout.projectDirectory.file("../supabase/tests/inbox-contract-vectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(inboxVectors).withPropertyName("inboxContractVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// InboxItemActionsTest reads the shared item.save and item.set_details cases from the backend's tests folder.
val itemActionVectors = rootProject.layout.projectDirectory.file("../supabase/tests/inbox-item-action-vectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(itemActionVectors).withPropertyName("inboxItemActionVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// InboxRecipeParityTest reads the recipe JSON-LD vectors from the backend's tests folder (never a copy).
val recipeVectors = rootProject.layout.projectDirectory.file("../supabase/tests/recipe-jsonld-vectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(recipeVectors).withPropertyName("recipeJsonLdVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// InboxUrlSanitizerTest reads the shared link-cleaner vectors from the backend's tests folder (never a copy).
val urlSanitizeVectors = rootProject.layout.projectDirectory.file("../supabase/tests/url-sanitize-vectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(urlSanitizeVectors).withPropertyName("urlSanitizeVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}

// PushE2ETest and SealedPushTest read the shared push vectors from the backend's tests folder (never a copy).
val pushVectors = rootProject.layout.projectDirectory.file("../supabase/tests/push-e2e-vectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(pushVectors).withPropertyName("pushE2eVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}
