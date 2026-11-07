plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.share"
}

dependencies {
    // The lists a share goes to and the writes (ShareImports, over ListRepository).
    implementation(project(":core:data"))
    // What a share brings in and the sheet's rules (SharedContent, ShareForm, ShareImport).
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.compose.foundation)
    // The menus, the date picker, the alerts and touch feedback.
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
}

// ShareSourcesTest reads the iOS share extension it ports (this repository's ios/), so a change there reruns it.
val iosSources = rootProject.layout.projectDirectory.dir("../ios")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include("ClearlistShare/ShareView.swift", "ClearlistShare/ShareViewController.swift", "Clearlist/ContentView.swift")
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
