plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.barcode"
    // ML Kit runs only on a device: `connectedDebugAndroidTest` reads drawn barcodes with it.
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
}

dependencies {
    // The lookups (BarcodeLookup, BarcodeScanSession).
    implementation(project(":core:data"))
    // The product, the code kinds and what a read code is looked up as (BarcodeProduct, ScannedCodes).
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.compose.foundation)
    // Touch feedback (ripple) and the spinner.
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The camera permission prompt.
    implementation(libs.androidx.activity.compose)
    // The scanner's window (WindowCompat).
    implementation(libs.androidx.core.ktx)
    // The camera (PLAN §2.2): the live view and frames to read.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.compose)
    // On-device barcode reading (PLAN §2.2), as iOS reads codes with AVFoundation; the model is bundled.
    implementation(libs.mlkit.barcode.scanning)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(testFixtures(project(":core:data")))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    // Draws the barcodes the device test reads.
    androidTestImplementation(libs.zxing.core)
}
