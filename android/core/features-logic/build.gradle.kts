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

// The vector tests read the iOS tree's shared vectors, the backend's and the item pictures and kinds: an edit to any of them reruns the tests.
val sharedVectors =
    rootProject.layout.projectDirectory.run {
        files(
            dir("../ios/ClearlistTests").asFileTree.matching { include("*.json") },
            file("../supabase/tests/redact-plan-vectors.json"),
            file("../supabase/tests/list-matter-vectors.json"),
            file("../supabase/tests/item-icon-vectors.json"),
            file("core/designsystem/src/main/assets/item-icons.txt"),
            file("core/designsystem/src/main/assets/kinds.txt"),
            file("../supabase/tests/filing-pattern-vectors.json"),
        )
    }
tasks.withType<Test>().configureEach {
    inputs.files(sharedVectors).withPropertyName("sharedVectors").withPathSensitivity(PathSensitivity.RELATIVE)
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
