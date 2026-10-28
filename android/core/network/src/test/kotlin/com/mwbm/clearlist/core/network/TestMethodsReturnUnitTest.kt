package com.mwbm.clearlist.core.network

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * JUnit silently skips a @Test method that returns a value, as an
 * expression-bodied `= runBlocking { … }` ending in a non-Unit expression
 * does. This keeps every test in the module actually running.
 */
class TestMethodsReturnUnitTest {
    @Test
    fun `every test method returns nothing so JUnit runs it`() {
        val root =
            File(
                javaClass.protectionDomain.codeSource.location
                    .toURI(),
            )
        val classes =
            root
                .walkTopDown()
                .filter { it.extension == "class" && '$' !in it.name }
                .map {
                    Class.forName(
                        it
                            .relativeTo(root)
                            .path
                            .removeSuffix(".class")
                            .replace(File.separatorChar, '.'),
                    )
                }.toList()
        val tests = classes.flatMap { c -> c.declaredMethods.filter { m -> m.annotations.any { it.annotationClass.simpleName == "Test" } } }
        assertTrue(tests.size > 20)
        assertEquals(emptyList(), tests.filter { it.returnType != Void.TYPE }.map { "${it.declaringClass.simpleName}.${it.name}" })
    }
}
