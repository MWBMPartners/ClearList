import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/** An Android library module (`:core:database`, `:feature:*`, …). Needs an Android SDK. */
class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        extensions.configure<LibraryExtension> {
            configureAndroid(this, explicitApi = true)
            // Robolectric runs a library's tests on this SDK, as it does the app's.
            testOptions.targetSdk = libs.sdkLevel("android-targetSdk")
        }
    }
}
