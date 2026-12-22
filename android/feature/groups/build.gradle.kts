plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.groups"
}

dependencies {
    // The item rules, group logic and history's wording (core/features-logic), and the group wire types (core/network).
    implementation(project(":core:features-logic"))
    implementation(project(":core:network"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The view models over the real Room store and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}
