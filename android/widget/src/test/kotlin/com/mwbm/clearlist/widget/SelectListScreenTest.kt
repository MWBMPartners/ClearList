package com.mwbm.clearlist.widget

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Select List (iOS `SelectListIntent`): every list as "{emoji} {name}", the one the widget shows ticked, a tap choosing
 * one; and its look light and dark (src/test/screenshots/select-list/). iOS draws its configuration with the system's
 * own Edit Widget screen, so there is no app reference to set it beside.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class SelectListScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val groceries = WidgetListSnapshot.SAMPLE.copy(id = "groceries")
    private val loml = groceries.copy(id = "loml", name = "Things to do with the LOML", emoji = "❤️")
    private val packing = groceries.copy(id = "packing", name = "Generic packing", emoji = "🧳")
    private val lists = listOf(groceries, packing, loml)
    private val inGroup = listOf(groceries, packing.copy(groupName = "Holiday"), loml)
    private val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
    private val notSelected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, false)

    @Test
    fun `every list is offered with its emoji, the shown one ticked, and a tap chooses one`() {
        var chosen: String? = null
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) { SelectListScreen(lists, "GROCERIES") { chosen = it } }
        }
        compose.onNodeWithText("Select List").assertExists()
        compose.onNodeWithText("Choose which list to display in the widget.").assertExists()
        compose.onNodeWithText("List").assertExists()
        compose.onNodeWithText("🛒 Groceries").assertExists()
        compose.onNodeWithText("❤️ Things to do with the LOML").assertExists()
        compose.onNodeWithTag(selectListTag("groceries")).assert(selected)
        compose.onNodeWithTag(selectListTag("loml")).assert(notSelected)
        compose.onNodeWithTag(selectListTag("loml")).performClick()
        assertEquals("loml", chosen)
    }

    @Test
    fun `with no lists it says what the widget says`() {
        compose.setContent { ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) { SelectListScreen(emptyList(), null) {} } }
        compose.onNodeWithText("Open ClearList to sync lists").assertExists()
    }

    @Test
    fun `a list in a group says which under its name`() {
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) { SelectListScreen(inGroup, "groceries") {} }
        }
        compose.onNodeWithText("in Holiday").assertExists()
        compose.onNodeWithText("🧳 Generic packing").assertExists()
        compose.onNodeWithTag(selectListTag("packing")).assert(notSelected)
    }

    @Test
    fun light() = capture(false)

    @Test
    fun dark() = capture(true)

    @Test
    fun groupLight() = captureGroup(false)

    @Test
    fun groupDark() = captureGroup(true)

    private fun captureGroup(dark: Boolean) {
        compose.setContentForCapture {
            ClearlistTheme(
                ClearlistStyle.NATIVE,
                darkMode = dark,
            ) { SelectListScreen(inGroup, "groceries") {} }
        }
        compose.captureRoot("src/test/screenshots/select-list/select-list-group-${if (dark) "dark" else "light"}.png")
    }

    private fun capture(dark: Boolean) {
        compose.setContentForCapture { ClearlistTheme(ClearlistStyle.NATIVE, darkMode = dark) { SelectListScreen(lists, "groceries") {} } }
        compose.captureRoot("src/test/screenshots/select-list/select-list-${if (dark) "dark" else "light"}.png")
    }
}
