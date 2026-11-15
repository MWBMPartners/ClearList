package com.mwbm.clearlist

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The bill maths vectors (docs/plans/designs/M7-bills.md §2.7) can't drift between the platforms: iOS's
 * ClearlistTests/BillVectors.json is the canonical file, and `:core:features-logic`'s BillVectors.kt carries the same text
 * as a raw string, each line indented by 8 spaces, for its BillMathTest (on the JVM and on ART).
 */
class BillVectorsSourcesTest {
    private val ios: String by lazy {
        val root = IosSources.inputDir()
        File(root, "ClearlistTests/BillVectors.json").readText()
    }

    private val kotlinCopy: String by lazy {
        val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))
        File(root, "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/BillVectors.kt").readText()
    }

    @Test
    fun `the Kotlin vectors are the iOS BillVectors json, line for line`() {
        val quotes = "\"\"\""
        val start = kotlinCopy.indexOf("const val JSON: String =\n        $quotes\n")
        assertTrue("BillVectors.kt declares JSON as a raw string", start >= 0)
        val body =
            kotlinCopy.substring(
                kotlinCopy.indexOf(quotes, start) + quotes.length + 1,
                kotlinCopy.lastIndexOf("\n        $quotes") + 1,
            )
        val lines = body.removeSuffix("\n").split("\n")
        for (line in lines) assertTrue("indented by 8 spaces: $line", line.startsWith(INDENT))
        assertTrue("the iOS file ends with a newline", ios.endsWith("\n"))
        assertEquals(ios.removeSuffix("\n").split("\n"), lines.map { it.removePrefix(INDENT) })
        // A raw string can't hold these as they are.
        assertFalse(ios.contains("$") || ios.contains(quotes))
    }

    private companion object {
        const val INDENT = "        "
    }
}
