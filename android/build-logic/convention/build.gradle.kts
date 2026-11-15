plugins {
    `kotlin-dsl`
}

// guardNetwork() is compiled into both projects from one file. Not a project dependency: :android-convention must not
// get the Kotlin Gradle plugin on its classpath.
kotlin.sourceSets.main {
    kotlin.srcDir("../shared/src/main/kotlin")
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
