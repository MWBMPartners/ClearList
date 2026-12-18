plugins {
    id("clearlist.android.feature")
}

android {
    namespace = "com.mwbm.clearlist.feature.receipts"
    // ML Kit runs only on a device: `connectedDebugAndroidTest` reads the synthetic receipts in src/androidTest/assets.
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
}

dependencies {
    // The parser, the receipt types, the PDF and upload sizes and the line assembly (ReceiptParser, OcrLayout).
    implementation(project(":core:features-logic"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The system photo picker, Files (OpenDocument) and the camera permission prompt.
    implementation(libs.androidx.activity.compose)
    // A picked photo's orientation, and the camera screen's window.
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.core.ktx)
    // The camera (PLAN §2.2): capture and its Compose viewfinder.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.compose)
    // On-device text recognition (PLAN §2.2), as iOS reads receipts with Vision.
    implementation(libs.mlkit.text.recognition)
    // Every barcode on a photo is painted over before it is sent (GDPR sweep DV-02), as iOS does with Vision.
    implementation(libs.mlkit.barcode.scanning)
    // The review's view model over the real Room stores and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    // inMemoryClearlistDatabase.
    testImplementation(testFixtures(project(":core:database")))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

// BillScannerSourcesTest and GrocerySplitOfferSourcesTest read the Swift views their words come from (this repository's ios/): a change there reruns them.
iosSourceInputs(
    "../ios/Clearlist",
    "ViewsReceiptScannerView.swift",
    "ViewsGrocerySplitSheet.swift",
    "ViewsReceiptReviewView.swift",
    "ServicesAIScanNotice.swift",
)
