package com.mwbm.clearlist.feature.sharing

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The activity feed (iOS `ActivityFeedSheet`; iOS gives it no accessibility identifiers, so it's found by its words):
 * newest first in iOS's words with ages, each entry read by TalkBack as one, new entries as they come, the empty
 * state, and Done.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ActivityFeedSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var entries by mutableStateOf(ActivityFeedSamples.feed)
    private var dismissed = 0

    private fun show(initial: List<ActivityEntry>) {
        entries = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace()) {
                    ActivityFeedSheet(
                        entries,
                        onDismiss = { dismissed++ },
                        now = ShareListSamples.now,
                        zone = ShareListSamples.zone,
                        initialDetent = SheetDetent.Large,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    /** The feed's rows as TalkBack reads them, top to bottom: each one's texts in order. */
    private fun rows(): List<List<String>> =
        compose
            .onAllNodes(hasAnyAncestor(hasTestTag("activity-feed")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }
            .map { node -> node.texts() }

    private fun SemanticsNode.texts(): List<String> = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    @Test
    fun `the feed reads newest first, in iOS's words, each entry as one line with how long ago`() {
        show(ActivityFeedSamples.feed.reversed())
        compose.onNodeWithText("Activity").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        assertEquals(
            listOf(
                listOf("Aleesha", " added 🍷 Wine tasting", "2 min ago"),
                listOf("Sam", " checked off 🎭 The play that goes wrong", "15 min ago"),
                listOf("Aleesha", " is getting 🧺 Picnic in the park", "40 min ago"),
                listOf("Sam", " gave 🍿 Cinema night to Aleesha", "1 hr ago"),
                listOf("Jo", " unchecked 🚢 Titanique", "3 hr ago"),
            ),
            rows().take(5),
        )
        // The avatar's initial is decorative: no row says it.
        assertTrue(rows().none { "A" in it || "S" in it })
    }

    @Test
    fun `entries that happen while it's open show at the top`() {
        show(ActivityFeedSamples.feed)
        entries =
            listOf(ActivityEntry("Kim", ActivityEntry.Kind.DeletedItem("🍷", "Wine tasting"), ShareListSamples.now.minusSeconds(60))) +
            ActivityFeedSamples.feed
        compose.waitForIdle()
        assertEquals(listOf("Kim", " removed 🍷 Wine tasting", "1 min ago"), rows().first())
    }

    @Test
    fun `with nothing yet it says so, and Done closes it`() {
        show(emptyList())
        compose.onNodeWithText("No Activity Yet").assertIsDisplayed()
        compose.onNodeWithText("Collaborator activity will appear here.").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("ago", substring = true).fetchSemanticsNodes().isEmpty())
        compose.onNode(hasText("Done") and hasClickAction()).performClick()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }
}
