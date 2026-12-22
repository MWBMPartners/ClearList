plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.cooking"
}

dependencies {
    // The session, the plan and the review's draft.
    implementation(project(":core:features-logic"))
    // AskForNotifications, at the first timer.
    implementation(project(":core:platform"))
    // The app's date and time pickers (EventDateDialog, EventTimeDialog), for the serving time.
    implementation(project(":feature:listdetail"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
}
