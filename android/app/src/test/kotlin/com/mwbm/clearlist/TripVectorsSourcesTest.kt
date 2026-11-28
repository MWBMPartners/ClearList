package com.mwbm.clearlist

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The trip days, re-flow and add-bar vectors (docs/plans/designs/M5-trips.md §5, §6.6, §7.5) can't drift between the
 * platforms: iOS's ClearlistTests/TripVectors.json is the canonical file, and `:core:features-logic`'s TripVectors.kt
 * carries the same text as a raw string, each line indented by 8 spaces, for its TripTimeTest, ReflowTest and
 * PlanTextParserTest (on the JVM and on ART).
 */
class TripVectorsSourcesTest {
    private val ios: String by lazy {
        val root = IosSources.inputDir()
        File(root, "ClearlistTests/TripVectors.json").readText()
    }

    private val kotlinCopy: String by lazy {
        val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))
        File(root, "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/TripVectors.kt").readText()
    }

    @Test
    fun `the Kotlin vectors are the iOS TripVectors json, line for line`() {
        val quotes = "\"\"\""
        val start = kotlinCopy.indexOf("const val JSON: String =\n        $quotes\n")
        assertTrue("TripVectors.kt declares JSON as a raw string", start >= 0)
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
