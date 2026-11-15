plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.itemdetail"
}

dependencies {
    // The stepper, pickers, price and photo rules (ItemDetail, ItemPhoto) and Purchase Intelligence (Analytics).
    implementation(project(":core:features-logic"))
    // Opening the item's link in a Custom Tab (LinkOpener).
    implementation(project(":core:platform"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The system photo picker (PickVisualMedia).
    implementation(libs.androidx.activity.compose)
    // The emoji picker (iOS opens the emoji keyboard) and the item's photo.
    implementation(libs.androidx.emoji2.emojipicker)
    implementation(libs.coil.compose)
    // A picked photo's orientation, and scaling it (core-ktx).
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.turbine)
    // The view model over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}

// PlanSourcesTest and LinkSourcesTest read the Swift views their words come from (this repository's ios/): a change there reruns them.
iosSourceInputs(
    "../ios/Clearlist",
    "ViewsPlanDetailsSection.swift",
    "ViewsItemDetailSheet.swift",
    "ViewsItemLinkSection.swift",
    "ViewsComponentsItemRow.swift",
    "ViewsListDetailView.swift",
)
