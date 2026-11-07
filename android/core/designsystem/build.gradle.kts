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
    // A list's icon from its emoji and type (ListIcon); Quick Add chips.
    api(project(":core:catalog"))
    // The countdown pill's text and ticks (EventText) and item rows' people (AssignablePerson).
    api(project(":core:features-logic"))
    api(libs.androidx.compose.foundation)
    // The countdown pill ticks only while the screen is started (LocalLifecycleOwner, repeatOnLifecycle).
    implementation(libs.androidx.lifecycle.runtime.compose)
    // A base for stock components only, coloured from the tokens; Dynamic Color stays off.
    api(libs.androidx.compose.material3)
    // A sheet's dialog window draws the status bar's icons for the theme (WindowCompat).
    implementation(libs.androidx.core.ktx)
}
