import io.github.takahirom.roborazzi.RoborazziExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies

/**
 * Screenshot tests: Compose rendered by Robolectric's native graphics and compared by Roborazzi with the images
 * kept in git under the module's `src/test/screenshots/`. `roborazzi.test.verify=true` (gradle.properties) makes
 * every unit-test run compare, so `check` fails on any visual change; `recordRoborazziDebug` writes new images.
 * Every capture goes through `:testing:screenshot`, which waits for each window's newest frame first.
 */
class AndroidRoborazziConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("io.github.takahirom.roborazzi")
        extensions.configure<RoborazziExtension> {
            outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
        }
        dependencies {
            "testImplementation"(libs.findLibrary("robolectric").get())
            "testImplementation"(libs.findLibrary("androidx-test-ext-junit").get())
            "testImplementation"(libs.findLibrary("androidx-compose-ui-test-junit4").get())
            "testImplementation"(libs.findLibrary("roborazzi").get())
            "testImplementation"(libs.findLibrary("roborazzi-compose").get())
            "testImplementation"(libs.findLibrary("roborazzi-junit-rule").get())
            // Captures that wait for every window to commit its frame (setContentForCapture, captureRoot, captureScreen).
            "testImplementation"(project(":testing:screenshot"))
            // The empty Activity Compose tests set their content in; debug only, so release builds never ship it.
            "debugImplementation"(libs.findLibrary("androidx-compose-ui-test-manifest").get())
        }
    }
}
