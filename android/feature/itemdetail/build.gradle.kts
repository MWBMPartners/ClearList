plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.itemdetail"
}

dependencies {
    // The list store and repository the sheet reads and writes through, the emoji memory and the receipts.
    implementation(project(":core:data"))
    // The stepper, pickers, price and photo rules (ItemDetail, ItemPhoto) and Purchase Intelligence (Analytics).
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    // Opening the item's link in a Custom Tab (LinkOpener).
    implementation(project(":core:platform"))
    implementation(libs.androidx.compose.foundation)
    // The pickers' menus and the delete confirmation.
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The system photo picker (PickVisualMedia).
    implementation(libs.androidx.activity.compose)
    // The emoji picker (iOS opens the emoji keyboard) and the item's photo.
    implementation(libs.androidx.emoji2.emojipicker)
    implementation(libs.coil.compose)
    // A picked photo's orientation, and scaling it (core-ktx).
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
}

// PlanSourcesTest and LinkSourcesTest read the Swift views their words come from (this repository's ios/): a change there reruns them.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include(
                    "ViewsPlanDetailsSection.swift",
                    "ViewsItemDetailSheet.swift",
                    "ViewsItemLinkSection.swift",
                    "ViewsComponentsItemRow.swift",
                    "ViewsListDetailView.swift",
                )
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
