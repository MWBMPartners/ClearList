import com.android.build.api.dsl.TestExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * A test-only module that drives the installed app on a device (`com.android.test`): `:baselineprofile`'s Macrobenchmark
 * journeys. Its code runs only on a device or emulator (it has no host tests), at API 28 and up, as Macrobenchmark needs.
 */
class AndroidTestConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) =
        with(target) {
            pluginManager.apply("com.android.test")
            // Formatting is part of `check`, as in every other module.
            pluginManager.apply("org.jlleitschuh.gradle.ktlint")
            extensions.configure<TestExtension> {
                compileSdk = libs.sdkLevel("android-compileSdk")
                defaultConfig.minSdk = MACROBENCHMARK_MIN_SDK
                defaultConfig.targetSdk = libs.sdkLevel("android-targetSdk")
                defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                compileOptions.sourceCompatibility = JavaVersion.VERSION_17
                compileOptions.targetCompatibility = JavaVersion.VERSION_17
            }
            extensions.configure<KotlinAndroidProjectExtension> {
                compilerOptions {
                    jvmTarget.set(JvmTarget.JVM_17)
                    allWarningsAsErrors.set(true)
                }
            }
        }

    private companion object {
        const val MACROBENCHMARK_MIN_SDK = 28
    }
}
