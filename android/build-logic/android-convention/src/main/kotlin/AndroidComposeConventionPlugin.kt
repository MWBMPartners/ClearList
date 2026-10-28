import com.android.build.api.dsl.CommonExtension
import com.android.build.gradle.api.AndroidBasePlugin
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType

/**
 * Jetpack Compose for an Android module: the Compose compiler (a Kotlin plugin, versioned with Kotlin)
 * and the Compose BOM, which versions every `androidx.compose` library.
 */
class AndroidComposeConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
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
