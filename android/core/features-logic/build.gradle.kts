plugins {
    id("clearlist.kotlin.library")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    api(project(":core:catalog"))
    // WeatherRequest builds the weather function's JSON bodies (holiday plan M4), which :core:data sends.
    api(libs.kotlinx.serialization.json)
    implementation(libs.zxing.core)
}
