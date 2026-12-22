package com.mwbm.clearlist.feature.listdetail

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a meal plan and a meal say once they have gone (iOS "Plan Not Available" and "Meal Not Available"). */
@RunWith(RobolectricTestRunner::class)
class MealGoneTest {
    @get:Rule
    val compose = createComposeRule()

    private var left = 0

    @Test
    fun `a plan that has gone says so, with a way back`() {
        compose.setContent { ClearlistTheme(style = ClearlistStyle.SOFT, darkMode = true) { PlanGone({ left++ }) } }
        compose.onNodeWithText("Plan Not Available", substring = true).assertIsDisplayed()
        compose.onNodeWithText("It was deleted or is no longer shared with you.", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("meal-plan-gone-back").performClick()
        assertEquals(1, left)
    }

    @Test
    fun `a removed meal says so and closes`() {
        compose.setContent { ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { MealGoneContent { left++ } } }
        compose.onNodeWithText("Meal Not Available", substring = true).assertIsDisplayed()
        compose.onNodeWithText("It was removed.", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("meal-gone-close").performClick()
        assertEquals(1, left)
    }
}
