plugins {
    id("clearlist.android.library")
    id("clearlist.android.room")
}

android {
    namespace = "com.mwbm.clearlist.core.database"
}

dependencies {
    api(project(":core:model"))
    api(project(":core:features-logic"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
