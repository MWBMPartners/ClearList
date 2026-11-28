plugins {
    `kotlin-dsl`
}

// guardNetwork() is compiled into both projects from one file. Not a project dependency: :android-convention must not
// get the Kotlin Gradle plugin on its classpath (AGP 9 needs AGP and Kotlin in one classloader, see below).
kotlin.sourceSets.main {
    kotlin.srcDir("../shared/src/main/kotlin")
}

dependencies {
    // AGP and Kotlin load once in the root project (see ../../build.gradle.kts): AGP 9 needs both in one classloader.
    compileOnly(libs.android.gradle.plugin)
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.asm.commons)
    implementation(libs.compose.compiler.gradle.plugin)
    implementation(libs.ksp.gradle.plugin)
    implementation(libs.hilt.gradle.plugin)
    implementation(libs.room.gradle.plugin)
    implementation(libs.roborazzi.gradle.plugin)
    implementation(libs.ktlint.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "clearlist.android.application"
            implementationClass = "AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "clearlist.android.library"
            implementationClass = "AndroidLibraryConventionPlugin"
        }
        // A screen module: library, compose, hilt and roborazzi, with the dependencies every screen shares.
        register("androidFeature") {
            id = "clearlist.android.feature"
            implementationClass = "AndroidFeatureConventionPlugin"
        }
        register("androidCompose") {
            id = "clearlist.android.compose"
            implementationClass = "AndroidComposeConventionPlugin"
        }
        register("androidHilt") {
            id = "clearlist.android.hilt"
            implementationClass = "AndroidHiltConventionPlugin"
        }
        register("androidRoom") {
            id = "clearlist.android.room"
            implementationClass = "AndroidRoomConventionPlugin"
        }
        register("androidRoborazzi") {
            id = "clearlist.android.roborazzi"
            implementationClass = "AndroidRoborazziConventionPlugin"
        }
        // The release build's check that R8 kept what the app reaches by name (M14c).
        register("androidR8Check") {
            id = "clearlist.android.r8check"
            implementationClass = "R8KeepCheckPlugin"
        }
        // A module of device-only tests of the installed app (:baselineprofile).
        register("androidTest") {
            id = "clearlist.android.test"
            implementationClass = "AndroidTestConventionPlugin"
        }
    }
}

dependencies {
    // R8KeepCheck is pure: its tests need no Android build.
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
