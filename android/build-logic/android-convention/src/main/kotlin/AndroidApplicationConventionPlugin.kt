import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import java.util.Properties

/** The installable apps (`:app` and `:wear`): SDK levels, the version and the upload signing. Needs an Android SDK. */
class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")
        extensions.configure<ApplicationExtension> {
            configureAndroid(this, explicitApi = false)
            defaultConfig.targetSdk = libs.sdkLevel("android-targetSdk")
            setVersion(target, this)
            setUploadSigning(target, this)
        }
    }

    /** From version.properties. Play needs each APK's version code to be its own, so the watch's is offset. */
    private fun setVersion(
        project: Project,
        android: ApplicationExtension,
    ) {
        val text = project.providers.fileContents(project.rootProject.layout.projectDirectory.file("version.properties")).asText.get()
        val values = Properties().apply { load(text.reader()) }
        val version = values.getProperty("version")?.trim().orEmpty()
        val build = values.getProperty("build")?.trim()?.toIntOrNull()
        if (version.isEmpty() || build == null || build !in 1 until WEAR_OFFSET) {
            throw GradleException("version.properties needs `version` and a `build` from 1 to ${WEAR_OFFSET - 1}")
        }
        android.defaultConfig.versionName = version
        android.defaultConfig.versionCode = if (project.path == ":wear") WEAR_OFFSET + build else build
    }

    /**
     * Signs release builds with the Play upload key when the environment names one (scripts/play-testing.sh does).
     * With neither variable set a release build stays unsigned. The key and its password are never in the repository.
     */
    private fun setUploadSigning(
        project: Project,
        android: ApplicationExtension,
    ) {
        val keystore = project.providers.environmentVariable("CLEARLIST_UPLOAD_KEYSTORE").orNull.orEmpty()
        val password = project.providers.environmentVariable("CLEARLIST_UPLOAD_KEYSTORE_PASSWORD").orNull.orEmpty()
        if (keystore.isEmpty() && password.isEmpty()) return
        if (keystore.isEmpty() || password.isEmpty() || !project.file(keystore).isFile) {
            throw GradleException("Upload signing needs CLEARLIST_UPLOAD_KEYSTORE (a file) and CLEARLIST_UPLOAD_KEYSTORE_PASSWORD")
        }
        val upload =
            android.signingConfigs.create("upload") {
                storeFile = project.file(keystore)
                storeType = "pkcs12"
                storePassword = password
                keyAlias = "clearlist-upload"
                keyPassword = password
            }
        android.buildTypes.getByName("release").signingConfig = upload
    }

    private companion object {
        const val WEAR_OFFSET = 1_000_000
    }
}
