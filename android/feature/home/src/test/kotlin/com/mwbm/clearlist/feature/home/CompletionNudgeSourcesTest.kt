package com.mwbm.clearlist.feature.home

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The "done" card's Archive against the Swift it comes from (ViewsHomeView.swift `completionNudgeCard`; F3 §6,
 * docs/plans/designs/F3-fewer-taps-everywhere.md), so a change on iOS fails here until Android follows.
 */
class CompletionNudgeSourcesTest {
    private val swift: String by lazy { IosSources.swift("ViewsHomeView.swift") }
    private val kotlin: String by lazy { File("src/main/kotlin/com/mwbm/clearlist/feature/home/HomeScreen.kt").readText() }

    @Test
    fun `the done card's Archive files the list as Completed in one tap, on both`() {
        val card = swift.substringAfter("private func completionNudgeCard(").substringBefore("// Dismiss")
        assertTrue("performArchive(list, reason: \"Completed\")" in card)
        assertTrue("listToArchive = list" !in card)
        val nudge = kotlin.substringAfter("CompletionNudgeCard(").substringBefore("onDismiss = ")
        assertTrue("actions.onArchive(list, ClearList.archiveReasons.first())" in nudge)
        assertTrue("requests.archive(list)" !in nudge)
    }
}
