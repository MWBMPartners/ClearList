package com.mwbm.clearlist.compat.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** That [JvmModuleTests] runs what the JDK runs, and that every class of the JVM modules links on ART. */
@RunWith(AndroidJUnit4::class)
class JvmClassesOnArtTest {
    @Test
    fun everyJvmTestClassRunsHere() {
        val tests = JvmTests.classes.map { it.name }.toSet()
        // A class that failed to load or lost its tests would drop out silently.
        val named = JvmTests.names.filter { it.endsWith("Test") || it.endsWith("Tests") }
        assertEquals(emptyList<String>(), named.filter { it !in tests && it !in JvmTests.buildOnly })
        assertTrue("found ${tests.size}", tests.size > 70)
        val expected = listOf("common.ServerBoundsTest", "catalog.ProductNameTest", "featureslogic.ReceiptsTest", "data.PersonalBackupTest")
        for (name in expected) assertTrue(name, "com.mwbm.clearlist.core.$name" in tests)
        assertTrue(JvmTests.buildOnly.all { it in JvmTests.names })
    }

    /** Each class with its methods' and fields' types resolved (not initialized): a type missing on Android fails here. */
    @Test
    fun everyJvmClassLinks() {
        val failures =
            JvmTests.names.mapNotNull { name ->
                runCatching {
                    val type = JvmTests.load(name)
                    type.declaredMethods
                    type.declaredFields
                    type.declaredConstructors
                    type.declaredClasses.forEach { nested ->
                        nested.declaredMethods
                        nested.declaredFields
                    }
                }.exceptionOrNull()?.let { "$name: $it" }
            }
        assertEquals(emptyList<String>(), failures)
        assertTrue("found ${JvmTests.names.size}", JvmTests.names.size > 300)
    }
}
