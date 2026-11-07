package com.mwbm.clearlist.feature.receipts

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.featureslogic.BuyAgainForm
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.testing.screenshot.captureRoot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Buy Again in each style, light and dark (src/test/screenshots/receipts/<state>-<style>-<mode>.png), beside the iOS
 * references docs/ios-reference/components/<state>-<style>-<mode>.png that tools/ios_gallery_buyagain.patch opens over
 * Home on the same receipts (Tesco on 28 Oct 2026, Sainsbury's on the 21st, Corner Shop on the 14th) and the gallery's
 * Groceries: from Home at the medium detent (`buyagain`) and the large one (`buyagain-large`), two lines unticked
 * (`buyagain-some`), just after Add (`buyagain-added`), opened on Tesco's receipt (`buyagain-receipt`), with no receipts
 * (`buyagain-empty`), with every line already on the list (`buyagain-onlist`), and from a receipt with no list to add to
 * (`buyagain-nolist`). iOS draws Home under the sheet; here it covers the style's canvas. `check` compares them pixel for
 * pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class BuyAgainScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val names = BuyAgainSamples.groceryItems.map { it.name }
    private val galleryReceipts = listOf(BuyAgainSamples.tesco, BuyAgainSamples.sainsburys, BuyAgainSamples.cornerShop)

    private fun home(receipts: List<Receipt> = galleryReceipts) =
        BuyAgainState(loaded = true, form = BuyAgainForm.of(receipts, null, names).appeared(), target = BuyAgainSamples.groceries)

    private fun show(
        state: BuyAgainState,
        detent: SheetDetent = SheetDetent.Medium,
    ) {
        compose.showForCapture(style, dark) { BuyAgainSheet(state, BuyAgainActions(), onDismiss = {}, initialDetent = detent) }
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/receipts/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /** iOS `buyagain-*`: the picker with Tesco chosen, its five new lines ticked, "Add 5 Items to List". */
    @Test
    fun fromHome() {
        show(home())
        capture("buyagain")
    }

    /** iOS `buyagain-large-*`: the same at the large detent. */
    @Test
    fun atTheLargeDetent() {
        show(home(), SheetDetent.Large)
        capture("buyagain-large")
    }

    /** iOS `buyagain-some-*`: the cheddar and the yoghurt unticked, "Add 3 Items to List". */
    @Test
    fun someUnticked() {
        val state = home()
        val unticked =
            state.form.availableItems
                .filter { it.name == "Mature Cheddar" || it.name == "Greek Yoghurt" }
                .fold(state.form) { form, item -> form.toggling(item) }
        show(state.copy(form = unticked))
        capture("buyagain-some")
    }

    /** iOS `buyagain-added-*`: "5 items added" over the greyed "Add 0 Items to List". */
    @Test
    fun justAdded() {
        val state = home()
        show(state.copy(form = state.form.added(5), isAdded = true))
        capture("buyagain-added")
    }

    /** iOS `buyagain-receipt-*`: opened on Tesco's receipt, no picker, Groceries' green as stored. */
    @Test
    fun fromAReceipt() {
        show(
            BuyAgainState(
                loaded = true,
                form = BuyAgainForm.of(galleryReceipts, BuyAgainSamples.tesco.id, names).appeared(),
                target = BuyAgainSamples.groceries,
                accentAsStored = true,
            ),
        )
        capture("buyagain-receipt")
    }

    /** iOS `buyagain-empty-*`: "🧾 No Receipts Yet". */
    @Test
    fun noReceipts() {
        show(home(emptyList()))
        capture("buyagain-empty")
    }

    /** iOS `buyagain-onlist-*`: Co-op's lines are all on Groceries: "✅ All items already on list". */
    @Test
    fun allOnTheList() {
        show(home(listOf(BuyAgainSamples.coop)))
        capture("buyagain-onlist")
    }

    /** iOS `buyagain-nolist-*`: "No List to Add To" at the medium detent, Done. */
    @Test
    fun noListToAddTo() {
        show(BuyAgainState(loaded = true, accentAsStored = true))
        capture("buyagain-nolist")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
