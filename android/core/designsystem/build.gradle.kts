plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.core.designsystem"
}

dependencies {
    // ListType and the list accent presets.
    api(project(":core:model"))
    // A list's icon from its emoji and type (ListIcon).
    implementation(project(":core:catalog"))
    api(libs.androidx.compose.foundation)
    // A base for stock components only, coloured from the tokens; Dynamic Color stays off.
    api(libs.androidx.compose.material3)
}
