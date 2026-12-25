package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.ClearList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * After Return the quick add keeps the keyboard for the next item, but not over an answer (iOS `keepsTyping`): the
 * keyboard goes with the field's focus. The focus manager is stood in for, because a test window is never in touch mode,
 * and out of it Android hands cleared focus straight back.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = HOME_QUALIFIERS)
class QuickAddKeyboardTest {
    @get:Rule
    val compose = createComposeRule()

    private val groceries = ClearList(id = testId(1), name = "Groceries")

    private var cleared = 0

    private val focus =
        object : FocusManager {
            override fun clearFocus(force: Boolean) {
                cleared++
            }

            override fun moveFocus(focusDirection: FocusDirection): Boolean = false
        }

    private fun returnKey(keepsTyping: Boolean) {
        val state = QuickAddState(listOf(groceries), groceries, {}, keepsTyping = { keepsTyping }) { _, _ -> true }
        compose.setContent {
            CompositionLocalProvider(LocalFocusManager provides focus) {
                ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { CompactQuickAdd(state) }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInput("oats")
        field.performImeAction()
        compose.waitForIdle()
    }

    @Test
    fun `stays after a plain add`() {
        returnKey(keepsTyping = true)
        assertEquals(0, cleared)
    }

    @Test
    fun `goes down over something to read`() {
        returnKey(keepsTyping = false)
        assertEquals(1, cleared)
    }
}
