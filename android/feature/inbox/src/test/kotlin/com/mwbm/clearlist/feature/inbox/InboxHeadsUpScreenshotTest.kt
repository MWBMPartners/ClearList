package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import com.mwbm.clearlist.core.data.inbox.InboxFinding
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The sheet's "Heads Up" group, light, dark and right to left (src/test/screenshots/inbox/heads-up-<mode>.png): an urgent clash, a
 * missing night and way home, a repeated receipt, totals that don't add up, and a recipe, with Open and Dismiss. There is no iOS
 * capture (the simulator can't run, B1), so these are the Android reference; `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxHeadsUpScreenshotTest(
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val dark get() = mode == "dark"
    private val rtl get() = mode == "rtl"

    private fun finding(
        id: String,
        check: String,
        severity: String,
        kind: String,
        message: String,
    ) = InboxFinding(id, check, severity, message, InboxFinding.Link(kind, id.substringAfter(':')), listOf(id.substringAfter(':')))

    private val findings =
        listOf(
            finding(
                "overlap:t1",
                "overlap",
                "urgent",
                "trip",
                "Walking tour and Lunch at Time Out overlap by 30 minutes on Lisbon. Check the times.",
            ),
            finding(
                "arrival_gap:t1",
                "arrival_gap",
                "urgent",
                "trip",
                "BA 501 gets in at 23:10, late for check-in at Hotel Avenida. Ask the stay if you can check in late.",
            ),
            finding(
                "missing_segment:t1",
                "missing_segment",
                "digest",
                "trip",
                "There's no flight or train home after BA 501 to Lisbon. The trip runs to 23 Dec. Add it if you've booked it.",
            ),
            finding(
                "duplicate_receipt:r1+r2",
                "duplicate_receipt",
                "digest",
                "receipt",
                "Pret on 9 Mar looks recorded twice for £8.45. Delete the extra if it's a repeat.",
            ),
            finding(
                "recipe_suggestion:c1",
                "recipe_suggestion",
                "digest",
                "recipe",
                "Dal: 1 of 3 ingredients seems to be on a shopping list already. ClearList doesn't know what's in your cupboard, so check what you have first.",
            ),
        )

    private fun show(
        list: List<InboxFinding>,
        canOpen: (InboxFinding) -> Boolean = { true },
        onOpen: (InboxFinding) -> Unit = {},
        onDismiss: (InboxFinding) -> Unit = {},
    ) = compose.setContentForCapture {
        ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                    InboxHeadsUpGroup(list, canOpen, onOpen, onDismiss)
                }
            }
        }
    }

    @Test
    fun headsUp() {
        show(findings, canOpen = { it.link.kind != "recipe" })
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/inbox/heads-up-$mode.png")
    }

    @Test
    fun openAndDismissReachTheirFinding() {
        val opened = ArrayList<String>()
        val dismissed = ArrayList<String>()
        show(findings, canOpen = { it.link.kind != "recipe" }, onOpen = { opened += it.id }, onDismiss = { dismissed += it.id })
        compose.onNodeWithTag(INBOX_HEADSUP_HEADER_TAG).assertIsDisplayed()
        compose.onNodeWithTag(inboxHeadsUpOpenTag("duplicate_receipt:r1+r2")).performClick()
        compose.onNodeWithTag(inboxHeadsUpDismissTag("overlap:t1")).performClick()
        assertEquals(listOf("duplicate_receipt:r1+r2"), opened)
        assertEquals(listOf("overlap:t1"), dismissed)
        // A recipe with nowhere to go has no Open.
        assertEquals(0, compose.onAllNodesWithTagCount(inboxHeadsUpOpenTag("recipe_suggestion:c1")))
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(
            androidx.compose.ui.test
                .hasTestTag(tag),
        ).fetchSemanticsNodes().size

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf("light"), arrayOf("dark"), arrayOf("rtl"))
    }
}
