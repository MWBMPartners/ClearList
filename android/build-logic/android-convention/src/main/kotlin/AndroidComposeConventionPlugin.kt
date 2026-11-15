import com.android.build.api.dsl.CommonExtension
import com.android.build.gradle.api.AndroidBasePlugin
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.PathSensitivity
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * Jetpack Compose for an Android module: the Compose compiler (a Kotlin plugin, versioned with Kotlin)
 * and the Compose BOM, which versions every `androidx.compose` library. The compiler reads
 * `compose-stability.conf`, the immutable classes of modules it doesn't compile.
 */
class AndroidComposeConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
        val stability = rootProject.layout.projectDirectory.file("build-logic/android-convention/compose-stability.conf")
        extensions.configure<ComposeCompilerGradlePluginExtension> {
            stabilityConfigurationFiles.add(stability)
        }
        // The compile tasks don't otherwise see the file's contents change (only its path is passed on): an edit to it
        // compiles every Compose module again, rather than leaving their skipping as it was.
        tasks.withType<KotlinCompile>().configureEach {
            inputs.file(stability).withPropertyName("composeStability").withPathSensitivity(PathSensitivity.NONE)
        }
        plugins.withType<AndroidBasePlugin> {
            extensions.getByType<CommonExtension>().buildFeatures.compose = true
        }
        dependencies {
            val bom = platform(libs.findLibrary("androidx-compose-bom").get())
            "implementation"(bom)
            "testImplementation"(bom)
            "androidTestImplementation"(bom)
            constraints {
                // Compose UI test brings Espresso 3.5, which looks up InputManager.getInstance(): gone in API 37.
                "testImplementation"(libs.findLibrary("androidx-test-espresso-core").get())
            }
        }
    }
}
