plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.test)
    // CrossOutSyncTest checks a merged item's counts and Collected group as iOS's port does (ListStats, ListDetail.collected).
    testImplementation(project(":core:features-logic"))
}

// PushE2ETest and SealedPushTest read the shared push vectors from the backend's tests folder (never a copy).
val pushVectors = rootProject.layout.projectDirectory.file("../supabase/tests/push-e2e-vectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(pushVectors).withPropertyName("pushE2eVectors").withPathSensitivity(PathSensitivity.RELATIVE)
}
