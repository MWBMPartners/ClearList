plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.ktlint.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("kotlinLibrary") {
            id = "clearlist.kotlin.library"
            implementationClass = "KotlinLibraryConventionPlugin"
        }
    }
}
