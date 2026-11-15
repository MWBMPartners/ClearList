package com.mwbm.clearlist

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The booking import vectors (holiday plan M9b §1) can't drift between the platforms: iOS's ClearlistTests/BookingVectors.json
 * is the canonical file, and `:core:features-logic`'s BookingVectors.kt carries the same text as raw strings (PART_1, PART_2,
 * ..., each at most 65,535 bytes, which is what a JVM string constant holds), each line indented by 8 spaces, for its
 * BookingImportTest (on the JVM and on ART). The parts joined must be the iOS file line for line. Same check as
 * TravelVectorsSourcesTest.
 */
class BookingVectorsSourcesTest {
    private val ios: String by lazy {
        val root = IosSources.inputDir()
        File(root, "ClearlistTests/BookingVectors.json").readText()
    }

    private val kotlinCopy: String by lazy {
        val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))
        File(root, "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/BookingVectors.kt").readText()
    }

    @Test
    fun `the Kotlin vectors are the iOS BookingVectors json, line for line`() {
        val quotes = "\"\"\""
        val lines = ArrayList<String>()
        var part = 1
        while (true) {
            val declaration = "const val PART_$part: String =\n        $quotes\n"
            val start = kotlinCopy.indexOf(declaration)
            if (start < 0) break
            val bodyStart = start + declaration.length
            val bodyEnd = kotlinCopy.indexOf("\n        $quotes", bodyStart - 1)
            assertTrue("PART_$part closes its raw string", bodyEnd >= 0)
            val body = kotlinCopy.substring(bodyStart, bodyEnd + 1)
            lines += body.removeSuffix("\n").split("\n")
            part++
        }
        assertTrue("BookingVectors.kt declares PART_1 and more", part > 2)
        assertTrue(
            "JSON joins every part",
            kotlinCopy.contains(
                "val JSON: String = " + (1 until part).joinToString(" + ") { "PART_$it" } + "\n",
            ),
        )
        for (line in lines) assertTrue("indented by 8 spaces: $line", line.isEmpty() || line.startsWith(INDENT))
        assertEquals(ios.removeSuffix("\n").split("\n"), lines.map { it.removePrefix(INDENT) })
        // A raw string can't hold these as they are.
        assertFalse(ios.contains("$") || ios.contains(quotes))
    }

    private companion object {
        const val INDENT = "        "
    }
}
