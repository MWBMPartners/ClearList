package com.mwbm.clearlist.feature.share

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The share sheet's controls and words (iOS ClearlistShare's `ShareView`), on a form the test holds. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class ShareSheetTest {
    @get:Rule
    val compose = createComposeRule()

    /** The sheet over [initial], every action applied to the form as the view model would. */
    private fun show(initial: ShareState): () -> ShareState {
        var state by mutableStateOf(initial)

        fun edit(change: (com.mwbm.clearlist.core.featureslogic.ShareForm) -> com.mwbm.clearlist.core.featureslogic.ShareForm) {
            state = state.copy(form = state.form?.let(change))
        }
        val actions =
            ShareActions(
                toggle = { key -> edit { it.toggle(key) } },
                rename = { key, name -> edit { it.rename(key, name) } },
                addItem = { edit { it.addItem() } },
                chooseList = { id -> edit { it.chooseList(id) } },
                setRecipe = { name -> edit { it.copy(recipeName = name) } },
                setDestination = { name -> edit { it.copy(destination = name) } },
                setTripType = { raw -> edit { it.copy(tripTypeRaw = raw) } },
                switchToItemImport = { edit { it.switchToItemImport() } },
                add = { state = state.copy(finished = true) },
            )
        compose.setContent { ShareFrame(dark = false) { ShareSheet(state, actions) {} } }
        return { state }
    }

    @Test
    fun `the item form has iOS's sections, the grocery list chosen, and adds what's ticked`() {
        val state = show(ShareSamples.state(ShareSamples.items))
        listOf("Add to Clearlist", "Add to", "List", "From recipe (optional)", "e.g. Tikka Masala", "Items to add", "Add item")
            .forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("Groceries").assertExists()
        // Each row's circle says what a tap does.
        compose.onNodeWithContentDescription("Don’t add Eggs").performClick()
        compose.onNodeWithContentDescription("Add Eggs").assertExists()
        assertEquals(listOf("Milk", "Sourdough", "Bananas"), state().form?.selectedItemNames)
        compose.onNodeWithTag(SHARE_RECIPE_TAG).performTextReplacement("Tikka Masala")
        assertEquals("Tikka Masala", state().form?.recipeName)
        compose.onNodeWithTag(SHARE_ADD_TAG).assertIsEnabled().performClick()
        assertTrue(state().finished)
    }

    @Test
    fun `add item gives a new row to name, and nothing ticked can't be added`() {
        val state = show(ShareSamples.state(ShareSamples.recipe))
        compose.onNodeWithText("www.bbcgoodfood.com").assertExists()
        compose.onNodeWithTag(SHARE_ADD_ITEM_TAG).performClick()
        compose.onNodeWithTag(shareItemNameTag(1)).performTextReplacement("Rice")
        assertEquals(listOf("Chicken tikka masala", "Rice"), state().form?.selectedItemNames)
        compose.onNodeWithTag(shareItemToggleTag(0)).performClick()
        compose.onNodeWithTag(shareItemToggleTag(1)).performClick()
        compose.onNodeWithTag(SHARE_ADD_TAG).assertIsNotEnabled()
    }

    @Test
    fun `the list menu offers every list`() {
        val state = show(ShareSamples.state(ShareSamples.items))
        compose.onNodeWithTag(SHARE_LIST_PICKER_TAG).performClick()
        compose.onNodeWithText("Things to do with the LOML").performClick()
        assertEquals(ShareSamples.lists[2].id, state().form?.selectedListId)
    }

    @Test
    fun `with no lists it says so and Add is off`() {
        show(ShareSamples.state(ShareSamples.items, lists = emptyList()))
        compose.onNodeWithText("No lists found. Open Clearlist first to sync your lists.").assertExists()
        compose.onNodeWithTag(SHARE_ADD_TAG).assertIsNotEnabled()
    }

    @Test
    fun `a booking shows the travel form, its trip type in a menu, and switches to item import`() {
        val state = show(ShareSamples.state(ShareSamples.travel))
        listOf(
            "Travel Booking",
            "✈️",
            "Travel Booking Detected",
            "Trip Details",
            "Start Date",
            "End Date",
            "Trip Type",
            "City",
            "Switch to Item Import",
            "Create Packing List",
            "30 Oct 2026",
            "4 Nov 2026",
        ).forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("Barcelona is confirmed").assertExists()
        compose.onNodeWithTag(SHARE_TRIP_TYPE_TAG).performClick()
        compose.onNodeWithText("Road Trip").performClick()
        assertEquals("roadTrip", state().form?.tripTypeRaw)
        compose.onNodeWithTag(SHARE_DESTINATION_TAG).performTextReplacement("")
        compose.onNodeWithTag(SHARE_CREATE_TAG).assertIsNotEnabled()
        compose.onNodeWithTag(SHARE_SWITCH_TAG).performClick()
        compose.onNodeWithText("Add to Clearlist").assertExists()
        compose.onNodeWithText("Items to add").assertExists()
    }

    @Test
    fun `account changed and a list gone are said as iOS says them`() {
        show(ShareSamples.state(ShareSamples.items).copy(error = ShareError.ACCOUNT_CHANGED))
        compose.onNodeWithText("Couldn’t Save Changes").assertExists()
        compose.onNodeWithText("Your Clearlist account changed. Reopen this action and try again.").assertExists()
    }

    @Test
    fun `items sent to the primary list instead say where they went`() {
        show(ShareSamples.state(ShareSamples.items).copy(redirected = ShareState.Redirected("Groceries", 2)))
        compose.onNodeWithText("Added to Groceries").assertExists()
        compose
            .onNodeWithText(
                "2 items from Siri or the Share sheet went to Groceries: the list they were sent to was deleted, archived or is read-only.",
            ).assertExists()
    }

    @Test
    fun `the item form offers Import into a Trip for a booking's text, and the travel form first`() {
        var imported = 0
        val actions = ShareActions(importBooking = { imported++ })
        compose.setContent {
            ShareFrame(dark = false) {
                ShareSheet(ShareSamples.state(ShareSamples.items).copy(canImportBooking = true), actions) {}
            }
        }
        compose.onNodeWithTag(SHARE_IMPORT_BOOKING_TAG).performClick()
        compose.onNodeWithText("Import into a Trip").assertExists()
        assertEquals(1, imported)
    }

    @Test
    fun `no Import into a Trip for short text`() {
        compose.setContent { ShareFrame(dark = false) { ShareSheet(ShareSamples.state(ShareSamples.items), ShareActions()) {} } }
        assertTrue(compose.onAllNodesWithTag(SHARE_IMPORT_BOOKING_TAG).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a shared pdf replaces both forms with its name and the import button`() {
        var imported = 0
        val state = ShareSamples.state(ShareSamples.items).copy(canImportBooking = true, pdfName = "Ticket.pdf")
        compose.setContent { ShareFrame(dark = false) { ShareSheet(state, ShareActions(importBooking = { imported++ })) {} } }
        compose.onNodeWithText("Import Booking").assertExists()
        compose.onNodeWithText("Ticket.pdf").assertExists()
        assertTrue(compose.onAllNodesWithText("Items to add").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag(SHARE_IMPORT_BOOKING_TAG).performClick()
        assertEquals(1, imported)
    }

    @Test
    fun `a pdf over ten megabytes says so and has no import button`() {
        val state = ShareSamples.state(ShareSamples.items).copy(pdfName = "Big.pdf", pdfTooLarge = true)
        compose.setContent { ShareFrame(dark = false) { ShareSheet(state, ShareActions()) {} } }
        compose.onNodeWithTag(SHARE_BOOKING_TOO_LARGE_TAG).assertExists()
        compose.onNodeWithText("This PDF is too large to import (over 10 MB).").assertExists()
        assertTrue(compose.onAllNodesWithTag(SHARE_IMPORT_BOOKING_TAG).fetchSemanticsNodes().isEmpty())
    }
}
