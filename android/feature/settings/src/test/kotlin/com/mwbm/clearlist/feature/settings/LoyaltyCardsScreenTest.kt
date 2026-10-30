package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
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
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.LoyaltyCardForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * Settings ▸ Loyalty Cards as a tap and TalkBack meet it (iOS `LoyaltyCardsView`, ViewsLoyaltyCardsView.swift): the
 * Features row pushing it, the cards as buttons with Delete as an action, the question Delete asks, the detail with
 * its number and points, the empty state, and Add Loyalty Card's templates, fields and Save. Sheets are drawn in place.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class LoyaltyCardsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(LoyaltySamples.STATE)
    private val saved = mutableListOf<LoyaltyCardForm>()
    private val deleted = mutableListOf<UUID>()
    private val actions =
        LoyaltyCardsActions(
            save = { form ->
                if (form.canSave) saved += form
                form.canSave
            },
            delete = { deleted += it },
        )

    /** Settings open on [page], Loyalty Cards showing [state] when pushed. */
    private fun show(
        initial: LoyaltyCardsState = state,
        page: SettingsPage = SettingsPage.LOYALTY_CARDS,
    ) {
        state = initial
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            SettingsFrame(
                SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false),
                page = page,
                subpages = SettingsSubpages(loyaltyCards = { onBack -> LoyaltyCardsPage(state, actions, onBack) }),
            )
        }
        compose.waitForIdle()
    }

    private fun heading(title: String) = compose.onAllNodes(hasText(title) and isHeading()).fetchSemanticsNodes().isNotEmpty()

    /** A card's row: the one button holding [name]. */
    private fun row(name: String): SemanticsNodeInteraction = compose.onNode(hasText(name, substring = true) and hasClickAction())

    private fun isButton() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun customAction(
        row: SemanticsNodeInteraction,
        label: String,
    ) {
        val actions = row.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { actions.single { it.label == label }.action() }
        compose.waitForIdle()
    }

    @Test
    fun `Features' Loyalty Cards row pushes the page, and Back comes back to Settings`() {
        show(page = SettingsPage.MAIN)
        compose
            .onNode(hasText("Loyalty Cards") and hasClickAction())
            .performScrollTo()
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
            ).performClick()
        compose.waitUntil(3_000) { heading("Loyalty Cards") }
        compose.onNodeWithText("Tesco Clubcard", substring = true).assertExists()

        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(3_000) { heading("Settings") }
    }

    @Test
    fun `each card is one button reading its name and store, newest first, with Delete as an action`() {
        show()
        val names = compose.onAllNodes(hasClickAction() and hasText("Tesco", substring = true)).fetchSemanticsNodes()
        assertEquals(1, names.size)
        val tesco = row("Tesco Clubcard")
        val text = tesco.fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertTrue("$text", text.containsAll(listOf("Tesco Clubcard", "Tesco")))
        val labels = tesco.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf("Delete"), labels)
        // The cards in the state's order, newest first.
        val tops = LoyaltySamples.CARDS.map { row(it.cardName).fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithContentDescription("Add Card").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    @Test
    fun `Delete asks first, names the card, and deletes it only once confirmed`() {
        show()
        customAction(row("Lidl Plus"), "Delete")
        compose.onNodeWithText("Delete \"Lidl Plus\"?").assertExists()
        compose.onNodeWithText("The card number and points settings will be removed. This can't be undone.").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(emptyList<UUID>(), deleted)

        customAction(row("Lidl Plus"), "Delete")
        compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        assertEquals(listOf(LoyaltySamples.LIDL.id), deleted)
        compose.onAllNodes(isDialog()).assertCountEquals(0)
    }

    @Test
    fun `a card already gone is asked about as just a card`() {
        show()
        customAction(row("Lidl Plus"), "Delete")
        state = state.copy(cards = state.cards - LoyaltySamples.LIDL)
        compose.waitForIdle()
        compose.onNodeWithText("Delete \"card\"?").assertExists()
    }

    @Test
    fun `a tap opens the card's detail - its number and points - and Done closes it`() {
        show()
        row("Sainsbury's Nectar").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("9826300012345678").assertExists()
        compose.onNodeWithText("Nectar Points").assertExists()
        compose.onNodeWithText("0.5p").assertExists()
        compose.onNodeWithText("per £1 spent").assertExists()
        compose.onNodeWithText("per point").assertExists()
        compose.onNodeWithText("1.0").assertExists()

        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("9826300012345678").assertCountEquals(0)
    }

    @Test
    fun `a card with no number shows no number, and its detail closes once the card has gone`() {
        show()
        row("Boots Advantage").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("4.0").assertExists()
        compose.onNodeWithText("Points").assertExists()

        state = state.copy(cards = state.cards - LoyaltySamples.BOOTS)
        compose.waitForIdle()
        compose.onAllNodesWithText("4.0").assertCountEquals(0)
        // Closed for good: the card coming back (the same row restored) doesn't open it again.
        state = LoyaltySamples.STATE
        compose.waitForIdle()
        compose.onAllNodesWithText("4.0").assertCountEquals(0)
    }

    @Test
    fun `with no cards it says so and Add Card opens Add Loyalty Card, as the bar's + does`() {
        show(LoyaltySamples.EMPTY)
        compose.onNodeWithText("No Loyalty Cards").assertExists()
        compose.onNodeWithText("Add your loyalty cards to track\npoints earned from receipts.").assertExists()
        compose.onNode(hasText("Add Card") and hasClickAction()).performClick()
        compose.waitUntil(3_000) { heading("Add Loyalty Card") }
        compose.onNodeWithText("Cancel").performClick()
        compose.waitUntil(3_000) { !heading("Add Loyalty Card") }

        compose.onNodeWithContentDescription("Add Card").performClick()
        compose.waitUntil(3_000) { heading("Add Loyalty Card") }
    }

    @Test
    fun `nothing shows before the cards have been read`() {
        show(LoyaltyCardsState())
        compose.onAllNodesWithText("No Loyalty Cards").assertCountEquals(0)
        assertTrue(heading("Loyalty Cards"))
    }

    @Test
    fun `a template fills the card's fields and is ticked, Custom clears them, and Save stores what's typed`() {
        // Over no cards, so the template's name is the only "Tesco Clubcard" on screen.
        show(LoyaltySamples.EMPTY)
        compose.onNodeWithContentDescription("Add Card").performClick()
        compose.waitUntil(3_000) { heading("Add Loyalty Card") }
        val save = compose.onNode(hasText("Save") and hasClickAction())
        save.assertIsNotEnabled()

        val tesco = compose.onNode(hasText("Tesco Clubcard") and isButton())
        tesco.assertIsNotSelected().performClick()
        tesco.assertIsSelected()
        compose.onNodeWithContentDescription("Card Name").assertTextEquals("Tesco Clubcard")
        compose.onNodeWithContentDescription("Store Name").assertTextEquals("Tesco")
        compose.onNodeWithContentDescription("Points Name").performScrollTo().assertTextEquals("Clubcard Points")
        save.assertIsEnabled()

        compose.onNode(hasText("Custom") and isButton()).performScrollTo().performClick()
        tesco.assertIsNotSelected()
        compose.onNodeWithContentDescription("Card Name").performScrollTo().assertTextEquals("")
        save.assertIsNotEnabled()

        compose.onNodeWithContentDescription("Card Name").performTextInput("Gym")
        compose.onNode(hasText("Custom") and isButton()).assertIsSelected()
        compose.onNodeWithContentDescription("Store Name").performTextInput("PureGym")
        compose.onNodeWithContentDescription("Card Number (optional)").performTextInput("123456")
        compose.onNodeWithContentDescription("Points per £1").performScrollTo().performTextReplacement("2.5")
        save.assertIsEnabled().performClick()
        compose.waitUntil(3_000) { !heading("Add Loyalty Card") }

        val form = saved.single()
        assertEquals("Gym", form.cardName)
        assertEquals("PureGym", form.storeName)
        assertEquals("123456", form.cardNumber)
        assertEquals("2.5", form.pointsPerPound)
        assertEquals("1.0", form.pointValue)
        // Custom kept the Tesco template's colour and format, as iOS's does.
        assertEquals("#00539F", form.accentHex)
        assertEquals("ean13", form.barcodeFormat)
    }

    @Test
    fun `the points rows name the app's currency`() {
        show(state.copy(currencyCode = "EUR"))
        compose.onNodeWithContentDescription("Add Card").performClick()
        compose.waitUntil(3_000) { heading("Add Loyalty Card") }
        compose.onNodeWithText("Points per €1").performScrollTo().assertExists()
        compose.onNodeWithText("Point value (cents)").assertExists()
    }

    @Test
    fun `the detail's points follow the currency too`() {
        show(state.copy(currencyCode = "EUR"))
        row("Sainsbury's Nectar").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("0.5 cents").assertExists()
        compose.onNodeWithText("per €1 spent").assertExists()
    }

    @Test
    fun `Save on the empty sheet does nothing`() {
        show()
        compose.onNodeWithContentDescription("Add Card").performClick()
        compose.waitUntil(3_000) { heading("Add Loyalty Card") }
        compose.onNode(hasContentDescription("Card Name")).performTextInput("Gym")
        // Off without a store name: a tap does nothing and the sheet stays.
        compose.onNode(hasText("Save") and hasClickAction()).assertIsNotEnabled()
        assertTrue(heading("Add Loyalty Card"))
        assertEquals(emptyList<LoyaltyCardForm>(), saved)
    }
}
