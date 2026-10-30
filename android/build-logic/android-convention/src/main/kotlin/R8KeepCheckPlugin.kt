import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register

/**
 * `verify<Variant>R8Keeps` for each minified variant of the app ([VerifyR8KeepsTask]), run by `assemble<Variant>` and
 * `bundle<Variant>`, so a release that R8 broke never gets built: `./gradlew :app:assembleRelease` checks it.
 */
class R8KeepCheckPlugin : Plugin<Project> {
    override fun apply(target: Project) =
        with(target) {
            val components = extensions.getByType<ApplicationAndroidComponentsExtension>()
            components.onVariants { variant ->
                if (!variant.isMinifyEnabled) return@onVariants
                val capitalized = variant.name.replaceFirstChar(Char::uppercaseChar)
                val verify =
                    tasks.register<VerifyR8KeepsTask>("verify${capitalized}R8Keeps") {
                        description = "Checks R8 kept what the ${variant.name} app reaches by name."
                        mapping.set(variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE))
                        mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
                        ownPackage.set(OWN_PACKAGE)
                        report.set(layout.buildDirectory.file("reports/r8/${variant.name}/keeps.txt"))
                    }
                variant.artifacts
                    .forScope(ScopedArtifacts.Scope.ALL)
                    .use(verify)
                    .toGet(ScopedArtifact.CLASSES, VerifyR8KeepsTask::allJars, VerifyR8KeepsTask::allDirectories)
                tasks
                    .matching { it.name == "assemble$capitalized" || it.name == "bundle$capitalized" }
                    .configureEach { dependsOn(verify) }
            }
        }

    private companion object {
        const val OWN_PACKAGE = "com.mwbm.clearlist."
    }
}
