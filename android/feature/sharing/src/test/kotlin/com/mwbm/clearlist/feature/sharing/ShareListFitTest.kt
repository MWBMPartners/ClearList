package com.mwbm.clearlist.feature.sharing

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.leadsBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The Share List sheet at font scale 2.0, Android's largest, left to right and in `ar-XB`'s right to left (AND-T15; the
 * app's `FontScaleScreensTest` does the same for the main screens): no text is cut off, splits a word or runs into the
 * next ([TextFit]), and in right to left an invite's words start at the right with its Send button at the left. No
 * images are recorded.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS, fontScale = 2.0f)
class ShareListFitTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(
        state: ShareListState,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                // The library's test application doesn't declare supportsRtl, so the direction is given as the screenshot tests do.
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(), LocalLayoutDirection provides direction) {
                    ShareListSheet(
                        state,
                        ShareListActions(),
                        onDismiss = {},
                        onLeave = {},
                        now = ShareListSamples.now,
                        zone = ShareListSamples.zone,
                        initialDetent = SheetDetent.Large,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(2.0f, compose.activity.resources.configuration.fontScale)
    }

    private fun assertFits() = assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))

    // Pseudo-locale text wraps each word in bidi marks, so the labels are found by their words.
    private fun invite() =
        compose.onNode(
            hasContentDescription("invite", substring = true) and hasContentDescription("Editor", substring = true) and
                !hasContentDescription("Send", substring = true),
        )

    private fun send() =
        compose.onNode(
            hasContentDescription("Send", substring = true) and hasContentDescription("editor", substring = true),
        )

    @Test
    @Config(qualifiers = "ar-rXB-$RTL_SIZE")
    fun `the share sheet fits at the largest text and right to left`() {
        show(ShareListSamples.owner(), LayoutDirection.Rtl)
        assertFits()
        assertTrue(leadsBefore(LayoutDirection.Rtl, invite(), send()))
    }

    @Test
    fun `the share sheet fits at the largest text, left to right`() {
        show(ShareListSamples.owner())
        assertFits()
        assertTrue(leadsBefore(LayoutDirection.Ltr, invite(), send()))
    }

    @Test
    fun `signing in fits at the largest text`() {
        show(ShareListSamples.signedOut())
        assertFits()
    }

    private companion object {
        const val RTL_SIZE = "w402dp-h874dp-hdpi"
    }
}
