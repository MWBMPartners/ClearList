package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.model.ListItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

/** The Details section (V2 A12): only what the item holds, the mark on what was read, and "Add Detail". */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class ItemFactsSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val saved = mutableListOf<DetailDraft>()
    private val changes = mutableListOf<Pair<String, DetailChange>>()

    private fun show(
        factsJson: String?,
        readOnly: Boolean = false,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.LEDGER, darkMode = true) {
                CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow()) {
                    ItemFactsSection(
                        ListItem(id = UUID.randomUUID(), name = "Lamp", factsJson = factsJson),
                        names = listOf(ItemDetailsLayout.Label("Size", "text", 1)),
                        currency = "GBP",
                        accent = Color.Blue,
                        readOnly = readOnly,
                        locale = Locale.UK,
                        save = { saved.add(it) },
                        change = { part, what -> changes.add(part to what) },
                        today = LocalDate.of(2026, 12, 22),
                    )
                }
            }
        }
    }

    @Test
    fun `what was read says so, and a date says how far off it is`() {
        show(
            """{"v":1,"fields":[{"id":"f1","label":"Cost","kind":"money","minor":1250,"currency":"GBP","basis":"printed"}],
            "dates":[{"id":"d1","role":"expires","start":"2026-12-25","basis":"you"}]}""",
        )
        compose.onNodeWithText("£12.50", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Read by AI", substring = true).assertIsDisplayed()
        compose.onNodeWithText("In 3 days", substring = true).assertIsDisplayed()
    }

    @Test
    fun `an item with nothing extra offers only Add Detail, and a suggested name is one tap`() {
        show(null)
        compose.onNodeWithText("Details").assertDoesNotExist()
        compose.onNodeWithTag(DetailTags.ADD).performClick()
        compose.onNodeWithText("Size").performClick()
        compose.onNodeWithTag(DetailEditorTags.VALUE).performTextInput("Large")
        compose.onNodeWithTag(DetailEditorTags.SAVE).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Size" to "Large"), saved.map { it.name to it.text })
    }

    @Test
    fun `details from a newer version are shown as such and can't be added to`() {
        show("""{"v":2}""")
        compose.onNodeWithText("Details from a newer version of ClearList. Update to see them.").assertIsDisplayed()
        compose.onNodeWithTag(DetailTags.ADD).assertDoesNotExist()
    }

    @Test
    fun `an expired date says it expired, and a repeating one how often`() {
        show(
            """{"v":1,"dates":[{"id":"d1","role":"expires","start":"2026-12-21"},
            {"id":"d2","role":"starts","start":"2026-12-25","repeats":{"every":3,"unit":"month"}}]}""",
        )
        compose.onNodeWithText("Expired yesterday", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Every 3 months", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a detail can be moved from its editor, only where there is somewhere to go`() {
        show(
            """{"v":1,"fields":[{"id":"f1","label":"Maker","kind":"text","text":"Elm"},
            {"id":"f2","label":"Colour","kind":"text","text":"Teal"}]}""",
        )
        compose.onNodeWithText("Teal").performClick()
        compose.onNodeWithTag(DetailEditorTags.MOVE_DOWN).assertDoesNotExist()
        compose.onNodeWithTag(DetailEditorTags.MOVE_UP).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("fields:f2" to DetailChange.MOVE_UP), changes)
    }
}
