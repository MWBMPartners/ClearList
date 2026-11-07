import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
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
            if (path != NETWORK_GUARD) "testRuntimeOnly"(project(NETWORK_GUARD))
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            guardNetwork()
        }
        exposeTestsForArt()
    }

    /**
     * The compiled tests, as the `jvm-tests` feature (with their test dependencies), so `:compat:device` can run
     * the same bytecode on ART. The app runs this module on Android, whose regex, ICU and java.* differ from the
     * JDK's. Nothing builds the jar unless that module asks for it.
     */
    private fun Project.exposeTestsForArt() {
        val tests = extensions.getByType<SourceSetContainer>().named("test")
        val testJar =
            tasks.register<Jar>("jvmTestsJar") {
                archiveClassifier.set("jvm-tests")
                from(tests.map { it.output })
            }
        configurations.consumable("jvmTestsElements") {
            extendsFrom(configurations.getByName("testImplementation"))
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
                attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
                attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
            }
            outgoing.capability("${project.group}:${project.name}-jvm-tests:${project.version}")
            outgoing.artifact(testJar)
        }
    }
}

private fun kotlin(module: String) = "org.jetbrains.kotlin:kotlin-$module"

/** Keeps every test off the network ([guardNetwork]); its own tests have it already. */
private const val NETWORK_GUARD = ":testing:network-guard"
