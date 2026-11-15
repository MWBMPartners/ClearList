plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.barcode"
    // ML Kit runs only on a device: `connectedDebugAndroidTest` reads drawn barcodes with it.
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
}

dependencies {
    // The product, the code kinds and what a read code is looked up as (BarcodeProduct, ScannedCodes).
    implementation(project(":core:features-logic"))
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
    testImplementation(testFixtures(project(":core:data")))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    // Draws the barcodes the device test reads.
    androidTestImplementation(libs.zxing.core)
}
