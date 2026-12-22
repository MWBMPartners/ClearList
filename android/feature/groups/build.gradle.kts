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
    // InvitationsViewModelTest runs over the real Room store.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
}
