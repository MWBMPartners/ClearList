plugins {
    id("clearlist.android.library")
}

android {
    namespace = "com.mwbm.clearlist.core.datastore"
    // The Android Keystore exists only on a device: `connectedDebugAndroidTest` checks the real key there.
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
}

dependencies {
    // PreferenceStore (from :core:sync), SessionStore, InviteTokenStore, AnthropicKeyStore (:core:network)
    // and AppSettings (:core:data) are the interfaces implemented here.
    api(project(":core:network"))
    api(project(":core:data"))
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.datastore)
    // SecretKeyProvider hands out a Tink Aead, so Tink is part of this module's API.
    api(libs.tink.android)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
