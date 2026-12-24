package com.mwbm.clearlist

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mwbm.clearlist.testing.screenshot.MainLooper

/** There is no Analytics tab (D48): Insights opens from Settings, here from Lists. */
internal fun ComposeTestRule.openInsights() {
    onNodeWithContentDescription("Settings").performClick()
    waitUntil(10_000) {
        MainLooper.idle()
        onAllNodesWithTag("settings-insights").fetchSemanticsNodes().isNotEmpty()
    }
    onNodeWithTag("settings-insights").performScrollTo().performClick()
    waitForIdle()
}
