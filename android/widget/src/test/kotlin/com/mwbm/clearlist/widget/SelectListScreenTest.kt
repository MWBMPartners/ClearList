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
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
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
    fun `the Style row offers Match App, Material You and the five styles, the chosen one ticked, and a tap chooses one`() {
        var chosen: WidgetStyleChoice? = null
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) {
                SelectListScreen(lists, "groceries", style = WidgetStyleChoice.TINT, onStyle = { chosen = it }) {}
            }
        }
        compose.onNodeWithText("Style").assertExists()
        for (label in listOf("Match App", "Material You", "Native", "Ledger", "Tint", "Soft", "Compact")) {
            compose.onNodeWithText(label).assertExists()
        }
        compose.onNodeWithTag(styleTag(WidgetStyleChoice.TINT)).assert(selected)
        compose.onNodeWithTag(styleTag(WidgetStyleChoice.MATCH_APP)).assert(notSelected)
        compose.onNodeWithTag(styleTag(WidgetStyleChoice.SOFT)).performClick()
        assertEquals(WidgetStyleChoice.SOFT, chosen)
    }

    @Test
    fun `a widget with no choice reads as Match App`() {
        compose.setContent { ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) { SelectListScreen(lists, "groceries") {} } }
        compose.onNodeWithTag(styleTag(WidgetStyleChoice.MATCH_APP)).assert(selected)
    }

    @Test
    fun `the Hide switch is absent unless the host is a lock screen`() {
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) { SelectListScreen(lists, "groceries") {} }
        }
        compose.onNodeWithTag(HIDE_ON_LOCK_SCREEN_TAG).assertDoesNotExist()
    }

    @Test
    fun `on a lock screen host the Hide switch is offered and toggles`() {
        var hidden: Boolean? = null
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) {
                SelectListScreen(lists, "groceries", showHideOnLockScreen = true, hideOnLockScreen = false, onHideOnLockScreen = {
                    hidden =
                        it
                }) {}
            }
        }
        compose.onNodeWithText("Hide on Lock Screen").assertExists()
        compose.onNodeWithTag(HIDE_ON_LOCK_SCREEN_TAG).performClick()
        assertEquals(true, hidden)
    }

    @Test
    fun `Now and Next offers the style alone`() {
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) { SelectListScreen(lists, null, nowNext = true) {} }
        }
        compose.onNodeWithText("Now and Next").assertExists()
        compose.onNodeWithText("Choose how the widget looks.").assertExists()
        compose.onNodeWithTag(selectListTag("groceries")).assertDoesNotExist()
        compose.onNodeWithTag(styleTag(WidgetStyleChoice.MATCH_APP)).assert(selected)
    }

    @Test
    fun light() = capture(false)

    @Test
    fun dark() = capture(true)

    @Test
    fun groupLight() = captureGroup(false)

    @Test
    fun groupDark() = captureGroup(true)

    @Test
    fun keyguardLight() = captureKeyguard(false)

    @Test
    fun keyguardDark() = captureKeyguard(true)

    /** A lock screen host's chooser: the Style row and the Hide switch. */
    private fun captureKeyguard(dark: Boolean) {
        compose.setContentForCapture {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = dark) {
                SelectListScreen(lists, "groceries", showHideOnLockScreen = true) {}
            }
        }
        compose.captureRoot("src/test/screenshots/select-list/select-list-keyguard-${if (dark) "dark" else "light"}.png")
    }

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
