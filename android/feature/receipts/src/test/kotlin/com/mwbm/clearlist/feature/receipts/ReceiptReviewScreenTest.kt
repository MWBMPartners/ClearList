package com.mwbm.clearlist.feature.receipts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ReceiptReviewForm
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/**
 * The review screen as TalkBack and a tap reach it (iOS `ReceiptReviewView`), over an iPhone-sized screen: its
 * headings and lines, each control of a line's editor, the totals and their mismatch, the foot, the check-off alert,
 * and the scanner's sheet staying up while a receipt is reviewed. Its edits run through [ReceiptReviewForm] here, as
 * the view model runs them.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ReceiptReviewScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private var form by mutableStateOf(ReceiptReviewForm.of(ReviewSamples.tesco, ReviewSamples.now))
    private var prompt by mutableStateOf<CheckOffPrompt?>(null)
    private var saving by mutableStateOf(false)
    private val calls = mutableListOf<String>()
    private val milk get() = ReviewSamples.tesco.items[0]
    private val eggs get() = ReviewSamples.tesco.items[2]

    private val actions =
        ReceiptReviewActions(
            cancel = { calls += "cancel" },
            storeName = { form = form.withStoreName(it) },
            day = { calls += "day $it" },
            paymentMethod = { form = form.withPaymentMethod(it) },
            loyaltyCard = { form = form.withLoyaltyCard(it) },
            householdMember = { form = form.withHouseholdMember(it) },
            toggleEditing = { form = form.toggleEditing(it) },
            rename = { id, name -> form = form.rename(id, name) },
            decrement = { form = form.decrement(it) },
            increment = { form = form.increment(it) },
            unitPrice = { id, text -> form = form.unitPriceTyped(id, text, Locale.UK) },
            category = { id, category -> form = form.withCategory(id, category) },
            verify = { form = form.verify(it) },
            remove = { form = form.remove(it) },
            addMissingItem = { form = form.addMissingItem() },
            subtotal = { form = form.withSubtotalText(it) },
            tax = { form = form.withTaxText(it) },
            total = { form = form.withTotalText(it) },
            addDifference = { form = form.addDifference(Locale.UK) },
            markAllVerified = { form = form.markAllVerified() },
            save = { calls += "save" },
            checkOff = { calls += "check off" },
            skipCheckOff = { calls += "skip" },
        )

    private fun show(
        cards: List<LoyaltyCard> = emptyList(),
        members: List<HouseholdMember> = emptyList(),
        fallback: String? = null,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone {
                    ReceiptReviewScreen(
                        ReceiptReviewState(
                            form,
                            aiFallbackMessage = fallback,
                            priceDeltas = ReviewSamples.deltas,
                            loyaltyCards = cards,
                            householdMembers = members,
                            isSaving = saving,
                            checkOff = prompt,
                        ),
                        actions,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun hasState(state: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = true))
        compose.waitForIdle()
    }

    private fun row(name: String) = compose.onNode(hasText(name) and hasRole(Role.Button), useUnmergedTree = false)

    private fun field(text: String) = compose.onNode(hasSetTextAction() and hasText(text))

    @Test
    fun `it reads as iOS's, the title and sections as headings, each line one button with its alert and status`() {
        show(fallback = ReviewSamples.LIMIT_MESSAGE)
        compose.onNodeWithText("Review Receipt").assert(isHeading())
        compose.onNodeWithText("STORE DETAILS").assert(isHeading())
        compose.onNodeWithText("ITEMS (5)").assert(isHeading())
        compose
            .onNodeWithContentDescription(
                "The AI didn't read this receipt, so your phone did. Check the items. ${ReviewSamples.LIMIT_MESSAGE}",
            ).assertIsDisplayed()
        compose.onNodeWithText("Store").assertIsDisplayed()
        field("Tesco").assertIsDisplayed()
        compose.onNodeWithText("28 Oct 2026").assert(hasRole(Role.Button))
        compose.onNodeWithText("Contactless").assertIsDisplayed()
        // A line is one button: its name, its unit price for more than one, its total and price alert together.
        row("Free Range Eggs").assert(hasText("2 × £1.85")).assert(hasText("£3.70"))
        compose.onNodeWithContentDescription("Down 12%").assertIsDisplayed()
        compose.onNodeWithContentDescription("Up 21%").assertIsDisplayed()
        row("Bananas").assert(hasState("Needs review"))
        compose.onNodeWithText("1 item to review").assertIsDisplayed()
        compose.onNodeWithText("Mark All Verified").assert(hasRole(Role.Button))
        compose.onNodeWithText("Save Receipt").assert(hasRole(Role.Button))
        scrollTo("TOTALS")
        compose.onNodeWithText("TOTALS").assert(isHeading())
    }

    @Test
    fun `a row's editor edits its line's name, quantity, unit price and aisle`() {
        show()
        row("Free Range Eggs").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Name").assertIsDisplayed()
        compose.onNodeWithText("Remove Item").assertIsDisplayed()
        compose.onNodeWithContentDescription("Increase Quantity").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        row("Free Range Eggs").assert(hasText("3 × £1.85")).assert(hasText("£5.55"))
        compose.onNodeWithContentDescription("Decrease Quantity").performClick()
        compose.onNodeWithContentDescription("Decrease Quantity").performClick()
        compose.onNodeWithContentDescription("Decrease Quantity").performClick()
        compose.waitForIdle()
        assertEquals(1, form.items.first { it.id == eggs.id }.quantity)

        field("1.85").performTextReplacement("2.40")
        compose.waitForIdle()
        row("Free Range Eggs").assert(hasText("£2.40"))
        field("Free Range Eggs").performTextReplacement("Eggs")
        compose.waitForIdle()
        assertEquals(AisleCategory.DAIRY, form.items.first { it.id == eggs.id }.category)
        compose.onNodeWithText("🥛 Dairy & Eggs").assert(hasRole(Role.DropdownList)).performClick()
        compose.onNodeWithText("🧊 Frozen").performClick()
        compose.waitForIdle()
        assertEquals(AisleCategory.FROZEN, form.items.first { it.id == eggs.id }.category)
        compose.onNodeWithText("🧊 Frozen").assertIsDisplayed()
    }

    @Test
    fun `Verified checks a line and closes its editor, and Remove Item takes it away`() {
        show()
        row("Bananas").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Verified").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Remove Item").assertDoesNotExist()
        row("Bananas").assert(hasState("Verified"))
        compose.onNodeWithText("1 item to review").assertDoesNotExist()

        row("Semi Skimmed Milk").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Remove Item").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Semi Skimmed Milk").assertDoesNotExist()
        compose.onNodeWithText("ITEMS (4)").assertIsDisplayed()
        assertTrue(form.items.none { it.id == milk.id })
    }

    @Test
    fun `Add Missing Item adds a New Item with its editor open`() {
        show()
        scrollTo("Add Missing Item")
        compose.onNodeWithText("Add Missing Item").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        scrollTo("New Item")
        row("New Item").assert(hasText("£0.00"))
        compose.onNodeWithText("Item name").assertIsDisplayed()
    }

    @Test
    fun `lines short of the total say so, and Add Difference makes it up`() {
        show()
        scrollTo("doesn't match")
        compose.onNodeWithText("Items total (£10.75) doesn't match receipt total (£11.50)").assertIsDisplayed()
        compose.onNodeWithText("Add as Miscellaneous").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Items total (£10.75) doesn't match receipt total (£11.50)").assertDoesNotExist()
        scrollTo("Miscellaneous")
        row("Miscellaneous").assert(hasText("£0.75"))
        // Retyping the total brings it back.
        scrollTo("TOTALS")
        // The subtotal reads 11.50 too: the total is the second.
        compose.onAllNodes(hasSetTextAction() and hasText("11.50"))[1].performTextReplacement("12.00")
        compose.waitForIdle()
        scrollTo("doesn't match")
        compose.onNodeWithText("Items total (£11.50) doesn't match receipt total (£12.00)").assertIsDisplayed()
    }

    @Test
    fun `Mark All Verified verifies every line, and Save Receipt saves`() {
        show()
        compose.onNodeWithText("Mark All Verified").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 item to review").assertDoesNotExist()
        row("Bananas").assert(hasState("Verified"))
        // FL2-S10: with every line verified there is nothing to verify, so no button for it.
        compose.onNodeWithText("Mark All Verified").assertDoesNotExist()
        compose.onNodeWithText("Save Receipt").performClick()
        assertEquals(listOf("save"), calls)
    }

    /** FL2-S8: the money fields are named for TalkBack, not "0.00". */
    @Test
    fun `the totals and a line's unit price are named for a screen reader`() {
        show()
        scrollTo("Subtotal")
        for (name in listOf("Subtotal", "Tax/VAT", "Total")) {
            compose.onNode(hasSetTextAction() and hasContentDescription(name)).assertExists()
        }
        scrollTo("Free Range Eggs")
        row("Free Range Eggs").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Unit Price")).assertExists()
    }

    @Test
    fun `the payment picker offers iOS's choices, Unknown for none`() {
        show()
        compose.onNodeWithText("Contactless").assert(hasRole(Role.DropdownList)).performClick()
        compose.waitForIdle()
        for (option in listOf("Unknown", "Card", "Cash", "Apple Pay", "Card (Visa)", "Card (Mastercard)", "Debit Card", "Credit Card")) {
            compose.onNode(hasText(option) and hasAnyAncestor(isPopup())).assertIsDisplayed()
        }
        compose.onNode(hasText("Unknown") and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
        assertEquals("", form.paymentMethod)
        compose.onNodeWithText("Unknown").assertIsDisplayed()
    }

    @Test
    fun `with cards there's a Loyalty Card row, and with a household a Shopped By row`() {
        val clubcard = LoyaltyCard(cardName = "Clubcard", storeName = "Tesco", emoji = "💙")
        val me = HouseholdMember(name = "You", emoji = "🙂", isCurrentUser = true)
        val jo = HouseholdMember(name = "Jo", emoji = "🦊")
        form = form.suggestingCardAndShopper(listOf(clubcard), listOf(me, jo))
        show(cards = listOf(clubcard), members = listOf(me, jo))
        compose.onNodeWithText("Loyalty Card").assertIsDisplayed()
        compose.onNodeWithText("💙 Clubcard").performClick()
        compose.onNode(hasText("None") and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
        assertEquals(null, form.loyaltyCardId)
        compose.onNodeWithText("Shopped By").assertIsDisplayed()
        compose.onNodeWithText("🙂 You").performClick()
        compose.onNode(hasText("🦊 Jo") and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
        assertEquals(jo.id, form.householdMemberId)
    }

    @Test
    fun `one person is no household, so no Shopped By row, and with no cards no Loyalty Card row`() {
        show(members = listOf(HouseholdMember(name = "You", isCurrentUser = true)))
        compose.onNodeWithText("Shopped By").assertDoesNotExist()
        compose.onNodeWithText("Loyalty Card").assertDoesNotExist()
    }

    @Test
    fun `the date opens the calendar, and OK keeps the day picked`() {
        form = form.copy(receiptDate = Instant.parse("2026-10-28T12:00:00Z"))
        show()
        compose.onNodeWithText("28 Oct 2026").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        assertEquals(listOf("day ${LocalDate.of(2026, 10, 28)}"), calls)
    }

    @Test
    fun `Cancel leaves, but not while saving`() {
        show()
        compose.onNodeWithText("Cancel").assert(hasRole(Role.Button)).performClick()
        saving = true
        compose.waitForIdle()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("cancel"), calls)
        compose.onNodeWithText("Cancel").assert(SemanticsMatcher("disabled") { it.config.getOrNull(SemanticsProperties.Disabled) != null })
    }

    @Test
    fun `after saving, the alert offers to check the list's items off, or skip`() {
        saving = true
        prompt = CheckOffPrompt(2, "Weekly Shop")
        show()
        compose.onNode(hasText("Check Off Grocery Items?") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText("Found 2 matching items in Weekly Shop.") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText("Check Off 2 Items") and hasAnyAncestor(isDialog())).performClick()
        compose.onNode(hasText("Skip") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("check off", "skip"), calls)
    }

    @Test
    fun `the scanner's sheet stays up under a swipe while a receipt is reviewed, as it doesn't while picking a photo`() {
        var phase by mutableStateOf(ScanPhase.REVIEW)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone {
                    ReceiptScannerSheet(
                        ReceiptScannerState(phase = phase, parsed = ReviewSamples.tesco),
                        ReceiptScannerActions(),
                        true,
                        null,
                        { _, _ -> ReceiptReviewScreen(ReceiptReviewState(form), actions) },
                    ) { calls += "dismissed" }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Review Receipt").performTouchInput { swipeDown(startY = top, endY = top + 700f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onNodeWithText("Review Receipt").assertIsDisplayed()
        assertTrue(calls.isEmpty())

        phase = ScanPhase.PICK_SOURCE
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Scan Receipt").performTouchInput { swipeDown(startY = top, endY = top + 700f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(listOf("dismissed"), calls)
    }
}
