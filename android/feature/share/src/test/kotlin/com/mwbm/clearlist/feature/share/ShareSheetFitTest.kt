package com.mwbm.clearlist.feature.share

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.leadsBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The share extension's sheet at font scale 2.0, Android's largest, and right to left (AND-T16): the item form and the
 * recipe form, none with text cut off, a split word or one text running into the next
 * ([TextFit]); right to left puts Cancel, the bar's leading button, on the right and Add on the left. No images are
 * recorded.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
class ShareSheetFitTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(
        state: ShareState,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            // The library's test application doesn't declare supportsRtl, so the direction is given as the screenshot tests do.
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                ShareFrame(dark = false) { ShareSheet(state, ShareActions()) {} }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(2.0f, compose.activity.resources.configuration.fontScale)
    }

    private fun assertFits() = assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))

    private fun assertBarMirrors(direction: LayoutDirection) =
        assertTrue(leadsBefore(direction, compose.onNodeWithTag(SHARE_CANCEL_TAG), compose.onNodeWithTag(SHARE_ADD_TAG)))

    @Test
    @Config(qualifiers = "ar-rXB-w402dp-h874dp")
    fun `the share extension's sheet fits at the largest text and right to left`() {
        show(ShareSamples.state(ShareSamples.items), LayoutDirection.Rtl)
        assertFits()
        assertBarMirrors(LayoutDirection.Rtl)
    }

    @Test
    fun `the item form fits at the largest text, left to right`() {
        show(ShareSamples.state(ShareSamples.items))
        assertFits()
        assertBarMirrors(LayoutDirection.Ltr)
    }

    @Test
    fun `the recipe form fits at the largest text`() {
        show(ShareSamples.state(ShareSamples.recipe))
        assertFits()
    }
}
