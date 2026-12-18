package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Port of iOS InboxCaptureHelpTests (InboxExportTests.swift): the help covers each way Android has and promises no universal gesture. */
@RunWith(AndroidJUnit4::class)
class InboxCaptureHelpTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `the help covers each way and promises no universal gesture`() {
        assertEquals(listOf("share-sheet", "pin", "assistant"), InboxCaptureHelp.topics.map { it.id })
        val all =
            (
                listOf(InboxCaptureHelp.intro, InboxCaptureHelp.footer) +
                    InboxCaptureHelp.topics.flatMap { listOf(it.title, it.note) + it.steps }
            ).joinToString(" ") { context.getString(it) }
        assertTrue(all.contains("depends on your phone") && all.contains("none of them works"))
        assertFalse(all.lowercase().contains("any phone") || all.contains("Clearlist"))
        assertTrue(InboxCaptureHelp.topics.all { it.steps.isNotEmpty() })
    }

    @Test
    fun `the help says what ClearList does not have instead of promising it`() {
        val footer = context.getString(InboxCaptureHelp.footer)
        assertTrue(footer.contains("no Quick Settings tile or home screen shortcut"))
        val assistant = InboxCaptureHelp.topics.single { it.id == "assistant" }
        assertTrue(assistant.steps.any { context.getString(it).contains("None of them saves to the Smart Inbox") })
    }
}
