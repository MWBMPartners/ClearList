package com.mwbm.clearlist.compat.device

import androidx.test.platform.app.InstrumentationRegistry
import dalvik.system.DexFile
import org.junit.internal.runners.statements.RunAfters
import org.junit.internal.runners.statements.RunBefores
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.runners.BlockJUnit4ClassRunner
import org.junit.runners.Suite
import org.junit.runners.model.FrameworkMethod
import org.junit.runners.model.Statement
import java.lang.reflect.Modifier

/**
 * Runs the JVM modules' own test classes (JUnit 5, through `kotlin.test`) on ART under AndroidJUnitRunner, which
 * runs JUnit 4: as JUnit Jupiter does on the JDK, each `@Test` method runs on a new instance between the class's
 * `@BeforeEach` and `@AfterEach` methods. The classes are the modules' test jars, the bytecode the JDK runs, with
 * only their names made dex-safe (build-logic's `DexSafeTestNames`: `gbp·uses·the·pound＇s·symbol`).
 */
class JvmTestsOnArt(
    suite: Class<*>,
) : Suite(suite, JvmTests.classes.map(::JupiterClassRunner))

/** The JVM modules' classes in this test APK, and which of them are JUnit 5 test classes. */
object JvmTests {
    /** The JVM modules' packages (`com.mwbm.clearlist.core.model`, `…common`, …, `…featureslogic`). */
    private const val PACKAGE = "com.mwbm.clearlist.core."

    /**
     * Tests of the build rather than of the code, which can't run on a device: nine read the iOS sources from the
     * repository (the vector tests too), the other walks the module's class files on disk. They run on the JDK with `check`.
     */
    val buildOnly: Set<String> =
        setOf(
            "com.mwbm.clearlist.core.data.IosSettingsSourcesTest",
            "com.mwbm.clearlist.core.data.IosReceiptSourcesTest",
            "com.mwbm.clearlist.core.data.IosIntentSourcesTest",
            "com.mwbm.clearlist.core.data.IosBillSourcesTest",
            "com.mwbm.clearlist.core.data.IosLinkPriceSourcesTest",
            "com.mwbm.clearlist.core.network.TestMethodsReturnUnitTest",
            "com.mwbm.clearlist.core.network.TripAiSourcesTest",
            "com.mwbm.clearlist.core.featureslogic.TripAiSnapshotVectorsTest",
            "com.mwbm.clearlist.core.featureslogic.StayVectorsTest",
            "com.mwbm.clearlist.core.featureslogic.BookingShapeVectorsTest",
        )

    /**
     * Every top-level class of the JVM modules (main and test) in the APK, by name. `DexFile` is deprecated, but
     * it is still how androidx.test finds a package's tests, and nothing replaces it.
     */
    @Suppress("DEPRECATION")
    val names: List<String> by lazy {
        val dex = DexFile(InstrumentationRegistry.getInstrumentation().context.packageCodePath)
        try {
            dex
                .entries()
                .toList()
                .filter { it.startsWith(PACKAGE) && '$' !in it }
                .sorted()
        } finally {
            dex.close()
        }
    }

    /** Loads [name] without initializing it, as reflection needs it. */
    fun load(name: String): Class<*> = Class.forName(name, false, JvmTests::class.java.classLoader)

    /** The test classes to run: those with a JUnit 5 `@Test` method, less [buildOnly]. */
    val classes: List<Class<*>> by lazy {
        names
            .filter { it !in buildOnly }
            .mapNotNull { name -> runCatching { load(name) }.getOrNull() }
            .filter { !Modifier.isAbstract(it.modifiers) && it.hasJupiterTests() }
    }

    private fun Class<*>.hasJupiterTests(): Boolean =
        generateSequence(this) { it.superclass }.any { type ->
            runCatching { type.declaredMethods.any { it.isAnnotationPresent(org.junit.jupiter.api.Test::class.java) } }
                .getOrDefault(false)
        }
}

/** One JUnit 5 test class as JUnit 4 runs it: Jupiter's `@Test`, `@BeforeEach` and `@AfterEach` in place of JUnit 4's. */
private class JupiterClassRunner(
    test: Class<*>,
) : BlockJUnit4ClassRunner(test) {
    override fun computeTestMethods(): List<FrameworkMethod> = testClass.getAnnotatedMethods(org.junit.jupiter.api.Test::class.java)

    override fun withBefores(
        method: FrameworkMethod,
        target: Any,
        statement: Statement,
    ): Statement {
        val befores = testClass.getAnnotatedMethods(BeforeEach::class.java)
        return if (befores.isEmpty()) statement else RunBefores(statement, befores, target)
    }

    override fun withAfters(
        method: FrameworkMethod,
        target: Any,
        statement: Statement,
    ): Statement {
        val afters = testClass.getAnnotatedMethods(AfterEach::class.java)
        return if (afters.isEmpty()) statement else RunAfters(statement, afters, target)
    }
}
