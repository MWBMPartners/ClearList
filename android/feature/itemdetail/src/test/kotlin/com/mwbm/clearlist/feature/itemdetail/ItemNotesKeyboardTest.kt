package com.mwbm.clearlist.feature.itemdetail

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * iOS `testItemNotesStayAboveKeyboard` (StylesAndKindsUITests.swift): fifteen lines typed into the notes field
 * (`item-notes`, three lines tall and growing without a cap) leave its bottom above the keyboard. The keyboard is a
 * 400 dp bottom inset delivered to the window as the system would deliver it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class ItemNotesKeyboardTest {
    @get:Rule
    val compose = createComposeRule()

    private val notes = mutableListOf<String>()
    private var view: View? = null

    private fun show() {
        compose.setContent {
            view = LocalView.current
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(),
                    LocalEmojiPicker provides EmojiPicker { _, _ -> },
                    LocalItemDetailZone provides ItemGallery.ZONE,
                    LocalPhotoImageLoader provides ItemGallery.immediateLoader(LocalContext.current),
                ) {
                    ItemDetailSheet(
                        ItemGallery.state(ItemGallery.loml, ItemGallery.play),
                        ItemDetailActions(setNotes = { notes += it }),
                        onDismiss = {},
                        initialDetent = SheetDetent.Large,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun keyboard(heightDp: Int) {
        val root = checkNotNull(view).rootView
        val px = (heightDp * root.resources.displayMetrics.density).toInt()
        val insets =
            WindowInsetsCompat
                .Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px))
                .setVisible(WindowInsetsCompat.Type.ime(), px > 0)
                .build()
        compose.runOnUiThread {
            // Down from the window's root: each view that installed a listener (Compose's insets holder) sees it.
            var v: View? = checkNotNull(view)
            while (v != null) {
                ViewCompat.dispatchApplyWindowInsets(v, insets)
                v = v.parent as? View
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `item notes stay above keyboard`() {
        show()
        val field = compose.onNodeWithTag(ITEM_NOTES_TAG)
        field.performScrollTo().performClick()
        keyboard(400)
        val keyboardTop = checkNotNull(view).rootView.height - 400 * checkNotNull(view).resources.displayMetrics.density

        for (line in 1..15) {
            field.performTextInput("Line $line\n")
            compose.waitForIdle()
        }

        assertTrue(notes.last().startsWith("Line 1\nLine 2\n"))
        assertEquals(15, notes.last().lines().count { it.startsWith("Line") })
        val bottom = field.fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("the notes field ends at $bottom, below the keyboard at $keyboardTop", bottom <= keyboardTop + 1f)
    }
}
