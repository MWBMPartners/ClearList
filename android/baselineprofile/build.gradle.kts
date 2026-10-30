plugins {
    id("clearlist.android.test")
    // Generates :app's baseline profile from BaselineProfileGenerator (androidx.baselineprofile, M14c).
    id("androidx.baselineprofile")
}

/**
 * The app's start-up and first-list journeys on a device, for its baseline profile (BaselineProfileGenerator) and
 * to measure them (StartupBenchmarks). Nothing here runs in `check`: it needs a device or the emulator. The command and
 * what it writes are in docs/PERFORMANCE.md.
 */
android {
    namespace = "com.mwbm.clearlist.baselineprofile"
    targetProjectPath = ":app"
}

baselineProfile {
    // The emulator or a phone attached with adb, not a Gradle-managed device: the build loop's Mac has one emulator.
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
