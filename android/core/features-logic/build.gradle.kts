plugins {
    id("clearlist.kotlin.library")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    api(project(":core:catalog"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.zxing.core)
}
