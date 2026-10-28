import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/**
 * A pure Kotlin/JVM module: builds and tests without an Android SDK.
 * Bytecode targets JVM 17 so Android modules can depend on it.
 */
class KotlinLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
        // Formatting is part of `check`; rules live in the root .editorconfig.
        pluginManager.apply("org.jlleitschuh.gradle.ktlint")
        val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = org.gradle.api.JavaVersion.VERSION_17
            targetCompatibility = org.gradle.api.JavaVersion.VERSION_17
        }
        extensions.configure<KotlinJvmProjectExtension> {
            explicitApi()
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_17)
                allWarningsAsErrors.set(true)
            }
        }
        dependencies {
            "testImplementation"(kotlin("test"))
            "testImplementation"(platform(libs.findLibrary("junit-bom").get()))
            "testRuntimeOnly"(libs.findLibrary("junit-platform-launcher").get())
        }
        tasks.withType<Test>().configureEach { useJUnitPlatform() }
    }
}

private fun kotlin(module: String) = "org.jetbrains.kotlin:kotlin-$module"
