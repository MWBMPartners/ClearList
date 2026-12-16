package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The AI hint (iOS `AIHintBanner`, ViewsComponentsAIHintBanner.swift): its message as text, the decorative sparkles,
 * and "Dismiss Tip" a button for TalkBack, 44 to touch, which dismisses; the banner itself only as tall as its text.
 */
@RunWith(AndroidJUnit4::class)
class AiHintBannerTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the message shows, and Dismiss Tip is a 48 dp button that dismisses`() {
        var dismissed = 0
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                AiHintBanner("Add items with Google Assistant", onDismiss = { dismissed++ })
            }
        }
        compose.onNodeWithText("Add items with Google Assistant").assertIsDisplayed()
        val dismiss =
            compose
                .onNodeWithContentDescription("Dismiss Tip")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val target = dismiss.getBoundsInRoot()
        // Android's minimum touch target (iOS: 44 pt; house style §9, audit L1).
        assertEquals(48.dp, target.bottom - target.top)
        assertEquals(48.dp, target.right - target.left)
        dismiss.performClick()
        assertEquals(1, dismissed)
        // The target overhangs: the banner is the text's line and 8 above and below, not the target and 16.
        val banner = compose.onRoot().getBoundsInRoot()
        assertTrue("${banner.bottom - banner.top}", banner.bottom - banner.top < 44.dp + 16.dp)
    }
}
