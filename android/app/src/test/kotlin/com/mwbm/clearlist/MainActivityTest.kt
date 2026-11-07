package com.mwbm.clearlist

import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Robolectric: the launcher Activity starts, with the Hilt application, and draws its content. */
@RunWith(AndroidJUnit4::class)
class MainActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun `launches and shows the app name`() {
        compose.onNodeWithText("ClearList").assertIsDisplayed()
    }

    @Suppress("DEPRECATION") // SOFT_INPUT_ADJUST_RESIZE: still what stops the pan in an edge-to-edge window.
    @Test
    fun `the keyboard resizes the window, which Compose pads, rather than panning it`() {
        // With no soft input mode the system also panned the window over Compose's own keyboard padding: on the API 37
        // emulator a list's header went off the top with a gap between its add bar and the keyboard.
        val mode = compose.activity.window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, mode)
    }
}
