plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.auth"
}

dependencies {
    implementation(project(":core:network"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // Sign in with Google through Credential Manager (Android's only sign-in).
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
}
