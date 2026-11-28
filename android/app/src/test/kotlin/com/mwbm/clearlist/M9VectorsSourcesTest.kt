package com.mwbm.clearlist

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * The M9 vectors (holiday plan M9, docs/plans/designs/M9a-now-next-map-optimise.md §1.2) can't drift between the platforms:
 * each iOS `ClearlistTests/<Name>Vectors.json` is the canonical file, and `:core:features-logic`'s `<Name>Vectors.kt` carries the
 * same text as a raw string, each line indented by 8 spaces, for its tests (on the JVM and on ART). One test per name, with
 * TravelVectorsSourcesTest's check; each M9 task that adds a vector file adds its name to [NAMES].
 */
@RunWith(Parameterized::class)
class M9VectorsSourcesTest(
    private val name: String,
) {
    private val ios: String by lazy {
        val root = IosSources.inputDir()
        File(root, "ClearlistTests/${name}Vectors.json").readText()
    }

    private val kotlinCopy: String by lazy {
        val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))
        File(root, "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/${name}Vectors.kt").readText()
    }

    @Test
    fun `the copy is the iOS json, line for line`() {
        val quotes = "\"\"\""
        val start = kotlinCopy.indexOf("const val JSON: String =\n        $quotes\n")
        assertTrue("${name}Vectors.kt declares JSON as a raw string", start >= 0)
        val body =
            kotlinCopy.substring(
                kotlinCopy.indexOf(quotes, start) + quotes.length + 1,
                kotlinCopy.lastIndexOf("\n        $quotes") + 1,
            )
        val lines = body.removeSuffix("\n").split("\n")
        for (line in lines) assertTrue("indented by 8 spaces: $line", line.isEmpty() || line.startsWith(INDENT))
        assertEquals(ios.removeSuffix("\n").split("\n"), lines.map { it.removePrefix(INDENT) })
        // A raw string can't hold these as they are.
        assertFalse(ios.contains("$") || ios.contains(quotes))
    }

    companion object {
        private const val INDENT = "        "

        /** The vector files, by name: `<Name>Vectors.json` and `<Name>Vectors.kt`. */
        private val NAMES = listOf("Optimise", "NowNext", "DayMap")

        @JvmStatic
        @Parameterized.Parameters(name = "the {0}Vectors copy is the iOS json, line for line")
        fun names(): List<String> = NAMES
    }
}
