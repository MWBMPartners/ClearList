package com.mwbm.clearlist

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The balance vectors (holiday plan M8, docs/plans/designs/M8-balances.md §2.12) can't drift between the platforms: iOS's
 * ClearlistTests/BalanceVectors.json is the canonical file, and `:core:features-logic`'s BalanceVectors.kt carries the same
 * text as a raw string, each line indented by 8 spaces, for its BalanceMathTest, FxTest, PaymentLinkTest, RecurrenceTest and
 * QuickExpenseTest (on the JVM and on ART). As BillVectorsSourcesTest, and byte for byte: the indent taken off, the copy's
 * UTF-8 is the file's.
 */
class BalanceVectorsSourcesTest {
    private val ios: ByteArray by lazy {
        val root = IosSources.inputDir()
        File(root, "ClearlistTests/BalanceVectors.json").readBytes()
    }

    private val kotlinCopy: String by lazy {
        val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))
        File(root, "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/BalanceVectors.kt").readText()
    }

    @Test
    fun `the Kotlin vectors are the iOS BalanceVectors json, byte for byte`() {
        val quotes = "\"\"\""
        val start = kotlinCopy.indexOf("const val JSON: String =\n        $quotes\n")
        assertTrue("BalanceVectors.kt declares JSON as a raw string", start >= 0)
        val body =
            kotlinCopy.substring(
                kotlinCopy.indexOf(quotes, start) + quotes.length + 1,
                kotlinCopy.lastIndexOf("\n        $quotes") + 1,
            )
        val lines = body.removeSuffix("\n").split("\n")
        for (line in lines) assertTrue("indented by 8 spaces: $line", line.startsWith(INDENT))
        val text = String(ios, Charsets.UTF_8)
        assertTrue("the iOS file ends with a newline", text.endsWith("\n"))
        // Line for line first, for a readable failure; then every byte.
        assertEquals(text.removeSuffix("\n").split("\n"), lines.map { it.removePrefix(INDENT) })
        assertArrayEquals(ios, lines.joinToString("") { it.removePrefix(INDENT) + "\n" }.toByteArray(Charsets.UTF_8))
        // A raw string can't hold these as they are, and a Kotlin copy can't hold a carriage return or a BOM unseen.
        assertFalse(text.contains("$") || text.contains(quotes) || text.contains("\r") || text.startsWith("﻿"))
    }

    private companion object {
        const val INDENT = "        "
    }
}
