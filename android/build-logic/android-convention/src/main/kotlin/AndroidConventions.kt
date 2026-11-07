import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

/** An SDK level pinned in the version catalog (`android-compileSdk`, `android-minSdk`, …). */
internal fun VersionCatalog.sdkLevel(name: String): Int = findVersion(name).get().requiredVersion.toInt()

/**
 * What every Android module shares: SDK levels, JVM 17 bytecode, Kotlin warnings as errors, ktlint,
 * and Android resources visible to Robolectric. AGP 9 compiles Kotlin itself (built-in Kotlin),
 * so no Kotlin Android plugin is applied.
 */
internal fun Project.configureAndroid(
    android: CommonExtension,
    explicitApi: Boolean,
) {
    // Formatting is part of `check`; rules live in the root .editorconfig.
    pluginManager.apply("org.jlleitschuh.gradle.ktlint")

    android.apply {
        compileSdk = libs.sdkLevel("android-compileSdk")
        defaultConfig.minSdk = libs.sdkLevel("android-minSdk")
        compileOptions.sourceCompatibility = JavaVersion.VERSION_17
        compileOptions.targetCompatibility = JavaVersion.VERSION_17
        // M14b: debug builds carry Android's pseudo-locales, en-XA (accented and longer) and ar-XB (right to left),
        // made from the English strings at build time; Robolectric renders screens in them, and so can a device set
        // to them in Developer options. Release builds never include them.
        android.buildTypes.matching { it.name == "debug" }.configureEach { isPseudoLocalesEnabled = true }
        testOptions.unitTests.isIncludeAndroidResources = true
        testOptions.unitTests.all {
            // Robolectric reaches into JDK internals; these are the flags it documents for JDK 17+.
            it.jvmArgs(robolectricJvmArgs)
            // No test may reach a real server: `AndroidJUnit4` runs Robolectric through the guard's runner.
            it.systemProperty("android.junit.runner", "com.mwbm.clearlist.testing.networkguard.GuardedRobolectricTestRunner")
            it.guardNetwork()
        }
    }
    extensions.configure<KotlinAndroidProjectExtension> {
        if (explicitApi) explicitApi()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            allWarningsAsErrors.set(true)
        }
    }
    dependencies {
        // Host tests run on JUnit 4, which Robolectric and Compose UI tests need.
        "testImplementation"(libs.findLibrary("junit4").get())
        "testRuntimeOnly"(project(":testing:network-guard"))
    }
}

// https://robolectric.org/getting-started/ ("Running with Java 17 and higher").
private val robolectricJvmArgs = listOf(
    "java.base/java.lang",
    "java.base/java.util",
    "java.base/java.io",
    "java.base/java.net",
    "java.base/java.security",
    "java.base/java.text",
    "java.base/jdk.internal.access",
    "java.desktop/java.awt.font",
    "jdk.compiler/com.sun.tools.javac.api",
).map { "--add-opens=$it=ALL-UNNAMED" }
