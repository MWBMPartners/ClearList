import com.android.build.api.instrumentation.InstrumentationScope
import com.android.build.api.variant.DeviceTestBuilder

plugins {
    id("clearlist.android.library")
}

// The JVM modules' own tests, run on ART by `connectedDebugAndroidTest`: the app runs that code on Android, whose
// regex (ICU), number and date formats, text breaking and java.* differ from the JDK's the tests usually run on.
// They are dexed at the app's minSdk, as the app dexes the modules. Nothing depends on this module.
android {
    namespace = "com.mwbm.clearlist.compat.device"
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    // Each JUnit jar has its own copy of the licence.
    packaging.resources.excludes += "META-INF/LICENSE*.md"
}

androidComponents {
    onVariants { variant ->
        // Kotlin test names have spaces and punctuation, which dex names can't (build-logic's DexSafeTestNames).
        variant.deviceTests[DeviceTestBuilder.ANDROID_TEST_TYPE]
            ?.instrumentation
            ?.transformClassesWith(DexSafeTestNames::class.java, InstrumentationScope.ALL) { it.rules.set(DexSafeTestNames.RULES) }
    }
}

/** Each module's compiled tests come as its `jvm-tests` feature (build-logic's `KotlinLibraryConventionPlugin`). */
val jvmModules =
    listOf(
        ":core:model",
        ":core:common",
        ":core:catalog",
        ":core:sync",
        ":core:network",
        ":core:data",
        ":core:features-logic",
        ":core:wear",
    )

dependencies {
    for (module in jvmModules) {
        androidTestImplementation(project(module))
        androidTestImplementation(project(module)) { capabilities { requireFeature("jvm-tests") } }
    }
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    // The annotations the runner reads (kotlin.test's @Test is JUnit 5's on the JVM).
    androidTestImplementation(platform(libs.junit.bom))
    androidTestImplementation(libs.junit.jupiter.api)
}
