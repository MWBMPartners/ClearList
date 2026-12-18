package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.HouseholdMemberForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * Settings ▸ Household as a tap and TalkBack meet it (iOS `HouseholdView`, ViewsHouseholdView.swift): the Features row
 * pushing it, each member as one element with "Member since …", Delete offered for everyone but the user and asked
 * about first, the empty state, and Add Member's name, avatars, colours and Add. Sheets are drawn in place.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class HouseholdScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(HouseholdSamples.STATE)
    private val added = mutableListOf<HouseholdMemberForm>()
    private val deleted = mutableListOf<UUID>()
    private val actions =
        HouseholdActions(
            add = { form ->
                if (form.canAdd) added += form
                form.canAdd
            },
            delete = { deleted += it },
        )

    private fun show(
        initial: HouseholdState = state,
        page: SettingsPage = SettingsPage.HOUSEHOLD,
    ) {
        state = initial
        // The members' dates are at midday UTC: the same day in the test machine's zone, wherever it is near Europe.
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            SettingsFrame(
                SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false),
                page = page,
                subpages = SettingsSubpages(household = { onBack -> HouseholdPage(state, actions, onBack) }),
            )
        }
        compose.waitForIdle()
    }

    private fun heading(title: String) = compose.onAllNodes(hasText(title) and isHeading()).fetchSemanticsNodes().isNotEmpty()

    private fun isButton() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    /** A member's row: the one element holding "Member since …" and [name]. */
    private fun row(name: String): SemanticsNodeInteraction = compose.onNode(hasText(name) and hasText("Member since", substring = true))

    private fun customAction(
        row: SemanticsNodeInteraction,
        label: String,
    ) {
        val actions = row.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { actions.single { it.label == label }.action() }
        compose.waitForIdle()
    }

    @Test
    fun `Features' Household row pushes the page, and Back comes back to Settings`() {
        show(page = SettingsPage.MAIN)
        compose
            .onNode(hasText("Household") and hasClickAction())
            .performScrollTo()
            .assert(isButton())
            .performClick()
        compose.waitUntil(3_000) { heading("Household") }
        row("Sam").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(3_000) { heading("Settings") }
    }

    @Test
    fun `each member is one element with their date, oldest first, the user marked You`() {
        show()
        val you = row("You")
        val text = you.fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertEquals(listOf("You", "You", "Member since 1 Mar 2026"), text.filter { it != HouseholdSamples.YOU.emoji })
        row("Sam").assert(hasText("Member since 14 Jun 2026"))
        val tops = listOf("You", "Sam", "Jo").map { row(it).fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithContentDescription("Add Member").assert(isButton())
    }

    @Test
    fun `everyone but the user offers Delete, which asks first and deletes only once confirmed`() {
        show()
        assertNull(row("You").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))
        customAction(row("Sam"), "Delete")
        compose.onNodeWithText("Delete “Sam”?").assertExists()
        compose.onNodeWithText("They'll be removed from your household. This can't be undone.").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(emptyList<UUID>(), deleted)

        customAction(row("Jo"), "Delete")
        compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        assertEquals(listOf(HouseholdSamples.JO.id), deleted)
        compose.onAllNodes(isDialog()).assertCountEquals(0)
    }

    @Test
    fun `the question keeps the name it was asked with, even once the member has gone`() {
        show()
        customAction(row("Sam"), "Delete")
        state = state.copy(members = state.members - HouseholdSamples.SAM)
        compose.waitForIdle()
        compose.onNodeWithText("Delete “Sam”?").assertExists()
    }

    @Test
    fun `with nobody it says so, and nothing shows before the members have been read`() {
        show(HouseholdSamples.EMPTY)
        compose.onNodeWithText("No Household Members").assertExists()
        compose.onNodeWithText("Track who does the shopping and compare spending per person.").assertExists()
        state = HouseholdState()
        compose.waitForIdle()
        compose.onAllNodesWithText("No Household Members").assertCountEquals(0)
        assertTrue(heading("Household"))
    }

    @Test
    fun `Add Member opens on 🧑 in Coral, picks an avatar and a colour, and adds what's typed`() {
        show()
        compose.onNodeWithContentDescription("Add Member").performClick()
        compose.waitUntil(3_000) { heading("Add Member") }
        val add = compose.onNode(hasText("Add") and isButton())
        add.assertIsNotEnabled()
        compose.onNode(hasText("🧑") and hasClickAction()).assertIsSelected()
        compose.onNode(hasContentDescription("Coral") and hasClickAction()).assertIsSelected()
        compose.onNode(hasContentDescription("Violet") and hasClickAction()).assertIsNotSelected()

        compose.onNode(hasText("👵") and hasClickAction()).performClick().assertIsSelected()
        compose.onNode(hasText("🧑") and hasClickAction()).assertIsNotSelected()
        compose
            .onNode(hasContentDescription("Violet") and hasClickAction())
            .performScrollTo()
            .performClick()
            .assertIsSelected()
        compose.onNode(hasContentDescription("Coral") and hasClickAction()).assertIsNotSelected()

        compose.onNodeWithContentDescription("Member name").performScrollTo().performTextInput("Grandma")
        add.assertIsEnabled().performClick()
        compose.waitUntil(3_000) { !heading("Add Member") }
        assertEquals(listOf(HouseholdMemberForm(name = "Grandma", emoji = "👵", colorHex = "#AF52DE")), added)
    }

    @Test
    fun `the avatars and colours are offered as iOS offers them, each a choice TalkBack can name`() {
        show()
        compose.onNodeWithContentDescription("Add Member").performClick()
        compose.waitUntil(3_000) { heading("Add Member") }
        for (emoji in listOf("👨", "👩", "🧑", "👦", "👧", "🧓", "👴", "👵", "🧒")) {
            compose
                .onNode(
                    hasText(emoji) and hasClickAction(),
                ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }
        for (color in listOf("Teal", "Coral", "Indigo", "Amber", "Emerald", "Rose", "Violet", "Orange")) {
            compose.onNode(hasContentDescription(color) and hasClickAction()).performScrollTo().assertExists()
        }
        compose.onNodeWithText("Cancel").performClick()
        compose.waitUntil(3_000) { !heading("Add Member") }
        assertEquals(emptyList<HouseholdMemberForm>(), added)
    }
}
