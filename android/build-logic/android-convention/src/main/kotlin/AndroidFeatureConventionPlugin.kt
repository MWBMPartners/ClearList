import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.dependencies

/**
 * A screen module (`:feature:*`, `:widget`): an Android library with Compose, Hilt and screenshot tests, the design
 * system, the data layer and the Compose libraries every screen draws with, and the test libraries every screen's
 * tests use (Robolectric and `androidx.test.ext:junit` come with Roborazzi). A module adds its own dependencies, and
 * declares the iOS files its source-pin tests read with `iosSourceInputs(...)`.
 */
class AndroidFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("clearlist.android.library")
        pluginManager.apply("clearlist.android.compose")
        pluginManager.apply("clearlist.android.hilt")
        pluginManager.apply("clearlist.android.roborazzi")
        extensions.create("iosSourceInputs", IosSourceInputs::class.java, target)
        dependencies {
            "implementation"(project(":core:designsystem"))
            "implementation"(project(":core:data"))
            // RecordingRealtimeSocket, RecordingListAlertsHost, testId and the in-memory store and scripted backend.
            "testImplementation"(testFixtures(project(":core:data")))
            // InMemorySessionStore, InMemoryInviteTokenStore and InMemoryAnthropicKeyStore.
            "testImplementation"(testFixtures(project(":core:network")))
            "implementation"(libs.findLibrary("androidx-compose-foundation").get())
            "implementation"(libs.findLibrary("androidx-compose-material3").get())
            "implementation"(libs.findLibrary("androidx-lifecycle-runtime-compose").get())
            "testImplementation"(libs.findLibrary("androidx-test-core").get())
            "testImplementation"(libs.findLibrary("kotlinx-coroutines-test").get())
            // IosSources and AndroidStrings, for the source-pin tests.
            "testImplementation"(project(":testing:ios-sources"))
        }
    }
}

/**
 * `iosSourceInputs("../ios/Clearlist", "ViewsFoo.swift", ...)`: the files under [dir] (relative to the Gradle root)
 * that match [includes] become inputs of every test task, so a change to an iOS view reruns the tests that read it
 * instead of passing from the build cache.
 */
abstract class IosSourceInputs(private val project: Project) {
    operator fun invoke(
        dir: String,
        vararg includes: String,
    ) {
        val root = project.rootProject.layout.projectDirectory.dir(dir)
        project.tasks.withType(Test::class.java).configureEach {
            inputs
                .files(project.fileTree(root) { include(*includes) })
                .withPropertyName("iosSources")
                .withPathSensitivity(PathSensitivity.RELATIVE)
        }
    }
}
