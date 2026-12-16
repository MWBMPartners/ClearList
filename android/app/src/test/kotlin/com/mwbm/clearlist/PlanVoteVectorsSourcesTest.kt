package com.mwbm.clearlist

import com.mwbm.clearlist.core.featureslogic.VoteTally
import com.mwbm.clearlist.core.featureslogic.VoteText
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The ideas-board rules (holiday plan M9.4) can't drift between the platforms: iOS's ClearlistTests/IdeaOrderVectors.json is
 * the canonical file, and `:core:features-logic`'s IdeaOrderVectors.kt carries the same text as a raw string, each line
 * indented by 8 spaces, for its PlanVotesTest (on the JVM and on ART). The vote button's words are Kotlin literals, pinned
 * here against the Swift ones (UtilitiesPlanVotes.swift:67-77).
 */
class PlanVoteVectorsSourcesTest {
    private val iosRoot by lazy { IosSources.inputDir() }

    private val kotlinCopy: String by lazy {
        val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))
        File(root, "core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/IdeaOrderVectors.kt").readText()
    }

    @Test
    fun `the Kotlin vectors are the iOS IdeaOrderVectors json, line for line`() {
        val ios = File(iosRoot, "ClearlistTests/IdeaOrderVectors.json").readText()
        val quotes = "\"\"\""
        val start = kotlinCopy.indexOf("const val JSON: String =\n        $quotes\n")
        assertTrue("IdeaOrderVectors.kt declares JSON as a raw string", start >= 0)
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

    @Test
    fun `the vote words are iOS's words`() {
        val swift = File(iosRoot, "Clearlist/UtilitiesPlanVotes.swift").readText()
        val body = swift.substringAfter("enum VoteText {")
        val cases =
            listOf(
                Triple("case (...0, false): return \"No votes\"", VoteTally(0, false), "No votes"),
                Triple("case (...1, true): return \"Your vote\"", VoteTally(1, true), "Your vote"),
                // The counts inflect ("^[\\(n) vote](inflect: true)"): the one case is the many case.
                Triple("case (_, false): return votes(tally.count)", VoteTally(1, false), "1 vote"),
                Triple("case (_, false): return votes(tally.count)", VoteTally(3, false), "3 votes"),
                Triple(
                    "case (_, true): return \"\\(votes(tally.count)), including yours\"",
                    VoteTally(3, true),
                    "3 votes, including yours",
                ),
            )
        for ((line, votes, expected) in cases) {
            assertTrue("UtilitiesPlanVotes.swift has: $line", line in body)
            assertEquals(expected, VoteText.value(votes))
        }
    }

    private companion object {
        const val INDENT = "        "
    }
}
