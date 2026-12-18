package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Smart Inbox's icon in Home's toolbar (iOS `inboxButton`, ViewsHomeView.swift): hidden, as today's toolbar, unless smart filing is
 * on or the inbox holds something; its count is the unresolved number and nothing else; the iOS identifiers are its tags.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = HOME_QUALIFIERS)
class HomeInboxTest {
    @get:Rule
    val compose = createComposeRule()

    private fun bar(
        inbox: HomeInbox,
        style: ClearlistStyle = ClearlistStyle.NATIVE,
        archived: Int = 0,
    ) = compose.setContent {
        ClearlistTheme(style = style, darkMode = false) {
            Column(Modifier.fillMaxWidth().background(ClearlistTheme.colors.canvas)) { HomeTopBar(archived, {}, {}, {}, inbox) }
        }
    }

    private fun hidden(style: ClearlistStyle) {
        bar(HomeInbox.Hidden, style)
        compose.onAllNodesWithTag(INBOX_BUTTON_TAG).assertCountEquals(0)
        compose.onAllNodesWithTag(INBOX_BADGE_TAG).assertCountEquals(0)
    }

    @Test
    fun `a native toolbar without the inbox has no icon and no count`() = hidden(ClearlistStyle.NATIVE)

    @Test
    fun `a compact toolbar without the inbox has no icon and no count`() = hidden(ClearlistStyle.COMPACT)

    @Test
    fun `a ledger toolbar without the inbox has no icon and no count`() = hidden(ClearlistStyle.LEDGER)

    @Test
    fun `smart filing on shows the icon with no number at zero`() {
        bar(HomeInbox(shown = true))
        compose.onNodeWithTag(INBOX_BUTTON_TAG).assertExists()
        compose.onAllNodesWithTag(INBOX_BADGE_TAG).assertCountEquals(0)
    }

    @Test
    fun `the count shows beside the icon and the icon opens the sheet`() {
        var opened = 0
        bar(HomeInbox(shown = true, badge = "3", value = "3 need you") { opened++ })
        compose.onNodeWithTag(INBOX_BADGE_TAG, useUnmergedTree = true).assertTextEquals("3")
        compose.onNodeWithTag(INBOX_BUTTON_TAG).performClick()
        assertEquals(1, opened)
        // TalkBack reads the icon's value; the badge is hidden from it.
        val state = compose.onNodeWithTag(INBOX_BUTTON_TAG).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals("3 need you", state)
        assertTrue(
            compose
                .onNodeWithTag(
                    INBOX_BADGE_TAG,
                    useUnmergedTree = true,
                ).fetchSemanticsNode()
                .config
                .contains(SemanticsProperties.HideFromAccessibility),
        )
    }

    private fun beforeArchive(style: ClearlistStyle) {
        bar(HomeInbox(shown = true, badge = "1"), style, archived = 2)
        val inbox = compose.onNodeWithTag(INBOX_BUTTON_TAG)
        val archive = compose.onNodeWithContentDescription("Archive (2)")
        inbox.assertExists()
        // The icon sits before the archive, as iOS orders them: to its left, left to right.
        assertTrue(inbox.getBoundsInRoot().left < archive.getBoundsInRoot().left)
    }

    @Test
    fun `the icon sits before the archive in a native toolbar`() = beforeArchive(ClearlistStyle.NATIVE)

    @Test
    fun `the icon sits before the archive in a compact toolbar`() = beforeArchive(ClearlistStyle.COMPACT)

    @Test
    fun `the icon sits before the archive in a ledger toolbar`() = beforeArchive(ClearlistStyle.LEDGER)
}

/** The toolbar with the icon in each state, in the three styles, light, dark and right to left. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class HomeInboxScreenshotTest(
    private val style: ClearlistStyle,
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        inbox: HomeInbox,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = mode == "dark") {
                CompositionLocalProvider(LocalLayoutDirection provides if (mode == "rtl") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Column(Modifier.size(402.dp, 84.dp).background(ClearlistTheme.colors.canvas)) {
                        // Room above the bar for the badge, which Home leaves to the status bar.
                        Spacer(Modifier.height(16.dp))
                        HomeTopBar(1, {}, {}, {}, inbox)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.captureRoot("src/test/screenshots/home/inbox-toolbar-${style.raw}-$name-$mode.png")
    }

    /** Smart filing on, nothing waiting: the tray alone. */
    @Test
    fun none() = shoot("none", HomeInbox(shown = true))

    /** Three need the person. */
    @Test
    fun count() = shoot("count", HomeInbox(shown = true, badge = "3", value = "3 need you"))

    /** A hundred or more. */
    @Test
    fun overflow() = shoot("overflow", HomeInbox(shown = true, badge = "99+", value = "120 need you"))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style ->
                listOf("light", "dark", "rtl").map { arrayOf(style, it) }
            }
    }
}
