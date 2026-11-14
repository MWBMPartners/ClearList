plugins {
    id("clearlist.android.library")
    id("clearlist.android.compose")
    id("clearlist.android.hilt")
    id("clearlist.android.roborazzi")
}

android {
    namespace = "com.mwbm.clearlist.feature.receipts"
    // ML Kit runs only on a device: `connectedDebugAndroidTest` reads the synthetic receipts in src/androidTest/assets.
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
}

dependencies {
    // The AI read and the allowance (ClaudeReceiptService, ScanAllowance), the scanner's read (ReceiptScanner).
    implementation(project(":core:data"))
    // The parser, the receipt types, the PDF and upload sizes and the line assembly (ReceiptParser, OcrLayout).
    implementation(project(":core:features-logic"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.compose.foundation)
    // Touch feedback (ripple).
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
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
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The review's view model over the real Room stores and sync engine, against the engine's scripted server.
    testImplementation(project(":core:database"))
    testImplementation(testFixtures(project(":core:data")))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

// BillScannerSourcesTest and GrocerySplitOfferSourcesTest read the Swift views their words come from (this repository's ios/): a change there reruns them.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(
            fileTree(iosSources) {
                include(
                    "ViewsReceiptScannerView.swift",
                    "ViewsGrocerySplitSheet.swift",
                    "ViewsReceiptReviewView.swift",
                )
            },
        ).withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
