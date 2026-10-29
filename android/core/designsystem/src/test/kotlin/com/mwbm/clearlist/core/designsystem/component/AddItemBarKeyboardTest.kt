package com.mwbm.clearlist.core.designsystem.component

import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * The add bar and the keyboard, in touch mode as on a phone: there clearing focus leaves nothing focused, where out of
 * it (Robolectric's default) the window hands focus straight back to its first focusable view. Robolectric applies
 * touch mode to windows made after it's set, so it's set before the Activity starts.
 */
@RunWith(AndroidJUnit4::class)
class AddItemBarKeyboardTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain =
        RuleChain
            .outerRule(
                object : ExternalResource() {
                    override fun before() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)

                    override fun after() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
                },
            ).around(compose)

    @Test
    fun `the add bar stops editing when the keyboard is closed, as iOS ends editing with it`() {
        // On the API 37 emulator Back (or the keyboard's own hide key) closed the keyboard but left the field focused,
        // so the Quick Add chips, which give way while the bar is focused, never came back on that screen.
        var focused = false
        lateinit var view: View
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                view = LocalView.current
                AddItemBar("", {}, {}, "#34C759", onFocusChange = { focused = it })
            }
        }

        fun keyboard(height: Int) {
            compose.runOnUiThread {
                val insets =
                    WindowInsetsCompat
                        .Builder()
                        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
                        .setVisible(WindowInsetsCompat.Type.ime(), height > 0)
                        .build()
                ViewCompat.dispatchApplyWindowInsets(view, insets)
            }
            compose.waitForIdle()
        }
        assertTrue(view.isInTouchMode)
        compose.onNodeWithTag("add-item").performClick()
        compose.waitForIdle()
        assertTrue("focused before the keyboard has come up", focused)
        keyboard(300)
        keyboard(800)
        assertTrue("focused while the keyboard is up", focused)
        keyboard(0)
        assertFalse("the keyboard closing ends editing", focused)
        // Focused again with no keyboard coming up (a hardware one), it stays focused.
        compose.onNodeWithTag("add-item").performClick()
        compose.waitForIdle()
        assertTrue(focused)
    }
}
