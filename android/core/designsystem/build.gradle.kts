plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.core.designsystem"
}

dependencies {
    // IosSources and AndroidStrings, for the source-pin tests.
    testImplementation(project(":testing:ios-sources"))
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
    // The view model stores of a sheet's showings (LocalActivity, LocalViewModelStoreOwner); both are on every screen's classpath.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // A photo's EXIF turn (exifMatrix).
    implementation(libs.androidx.exifinterface)
    // A sheet's dialog window draws the status bar's icons for the theme (WindowCompat).
    implementation(libs.androidx.core.ktx)
}

// The source pins read the iOS Swift (this repository's ios/): ComponentSourcesTest, ClearlistColorsTest, AppFontTest, SwipeGesturesTest and
// ItemRowTextTest read named views; SheetGeometryTest walks all of Clearlist/; ClearlistIconsTest walks the app, widget and share targets
// for the symbols they name. A change there reruns the tests.
val iosRoot = rootProject.layout.projectDirectory.dir("../ios")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosRoot) {
                include("Clearlist/**/*.swift", "ClearlistWidget/**/*.swift", "ClearlistShare/**/*.swift")
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
