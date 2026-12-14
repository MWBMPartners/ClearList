package com.mwbm.clearlist.feature.analytics

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.ExportDays
import com.mwbm.clearlist.core.featureslogic.SpendingExport
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Export Spending as TalkBack and a tap reach it (iOS `ExportSheet`), over an iPhone-sized screen: the title and Done,
 * the date pickers' hidden labels and days, each card as one button with its title and what it holds, "Preparing
 * Export…" while a file is made, and "Couldn't Export Spending" with its reason and OK.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
class ExportSheetTest : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private var state by mutableStateOf(ExportState(ExportDays(LocalDate.of(2025, 10, 29), LocalDate.of(2026, 10, 29))))
    private val calls = mutableListOf<String>()
    private var dismissed = 0

    private val actions =
        ExportActions(
            setStartDay = { calls += "from $it" },
            setEndDay = { calls += "to $it" },
            export = { calls += "export ${it.name}" },
            dismissFailure = { calls += "ok" },
        )

    private fun show() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                    ExportSheet(state, actions, onDismiss = { dismissed++ })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test
    fun `the sheet is titled Export Spending, and Done closes it`() {
        show()
        compose.onNode(hasText("Export Spending") and isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Done").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun `the date pickers read their hidden labels and days, and open the calendar`() {
        show()
        compose.onNode(hasText("Date Range") and isHeading()).assertIsDisplayed()
        compose
            .onNodeWithTag(ExportTags.FROM)
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("From")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "29 Oct 2025"))
        compose
            .onNodeWithTag(ExportTags.TO)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("To")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "29 Oct 2026"))
        compose.onNodeWithText("to").assertIsDisplayed()
        compose.onNodeWithTag(ExportTags.FROM).performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).assertExists()
    }

    @Test
    fun `each card is one button with its title and what it holds, and a tap exports it`() {
        show()
        val receipts = compose.onNodeWithTag(ExportTags.option(SpendingExport.ALL_RECEIPTS))
        receipts.assert(hasRole(Role.Button)).assert(hasClickAction())
        receipts.assert(hasText("All Receipts"))
        receipts.assert(
            hasText("Every item from every receipt with full details — dates, stores, prices, categories, loyalty points."),
        )
        compose
            .onNodeWithTag(ExportTags.option(SpendingExport.MONTHLY_SUMMARY))
            .assert(hasText("Monthly Summary"))
            .assert(hasText("One row per month with total spend, trip count, average per trip, top store and category."))
        compose
            .onNodeWithTag(ExportTags.option(SpendingExport.ITEM_PRICES))
            .assert(hasText("Item Prices"))
            .assert(hasText("Price history for every item across all receipts. Track price changes in a spreadsheet."))
        receipts.performClick()
        compose.onNodeWithTag(ExportTags.option(SpendingExport.ITEM_PRICES)).performClick()
        assertEquals(listOf("export ALL_RECEIPTS", "export ITEM_PRICES"), calls)
    }

    @Test
    fun `while a file is made it says so over the cards`() {
        show()
        compose.onNodeWithContentDescription("Preparing Export…").assertDoesNotExist()
        state = state.copy(isExporting = true)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Preparing Export…").assertIsDisplayed()
        // The cards under it take no taps; Done, above it, still does.
        compose.onNodeWithTag(ExportTags.option(SpendingExport.MONTHLY_SUMMARY)).performClick()
        assertEquals(emptyList<String>(), calls)
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun `a file that can't be written says why, and OK dismisses it`() {
        state = state.copy(failure = "write failed: ENOSPC (No space left on device)")
        show()
        compose.onNodeWithText("Couldn't Export Spending").assertIsDisplayed()
        compose.onNodeWithText("The export file couldn't be written. write failed: ENOSPC (No space left on device)").assertIsDisplayed()
        compose.onNodeWithText("OK").performClick()
        assertEquals(listOf("ok"), calls)
    }
}
