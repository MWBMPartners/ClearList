package com.mwbm.clearlist.feature.analytics

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistTab
import com.mwbm.clearlist.core.designsystem.component.StyleTabBar
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.AnalyticsInputs
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.AnalyticsSnapshot
import com.mwbm.clearlist.core.featureslogic.ChartInterval
import com.mwbm.clearlist.core.featureslogic.ItemLookup
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptDetail
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.ReceiptsHistory
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The receipts iOS's UI-test seed makes (`UITestReceiptSeed`, ServicesReceiptMaintenance.swift:87-171), as the iOS
 * references in docs/ios-reference/analytics/ were captured with it at 22:29-23:46 London time on 28 October 2026
 * (capture-log.txt): UI Test Superstore yesterday (16 lines, three of them with nutrition), UI Test Corner Shop 🛒 40
 * days before, UI Test Empty Receipt 3 days before. The eggs line is there twice with one id, as the seed mirrors it
 * (CloudKit can briefly hold a row twice): its lines show once, while the analytics count both, on iOS and here.
 * Room can't store such a pair (one id is one row), so on Android it only reaches the screens through a sample.
 *
 * Two things differ between the reference sets: Soft and Compact were captured on a fresh simulator, where iOS's
 * launch-time product-key rebuild (`ReceiptMaintenance`) turned the seed's keys ("whole milk 1 pint") into canonical
 * ones ("whole milk"), so their Items and Item Lookup name products without sizes; and an hour later, so the Corner
 * Shop's receipt, 40 days back from 23:38, is 19 September there (18 September here and in the other styles).
 */
internal object AnalyticsSamples {
    val now: Instant = Instant.parse("2026-10-28T22:30:00Z")
    val zone: ZoneId = ZoneId.of("Europe/London")
    val calendar: AnalyticsCalendar = AnalyticsCalendar(zone, DayOfWeek.MONDAY)
    private const val DAY = 86_400L
    private const val EGGS = 5

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private fun lines(
        receipt: Int,
        rows: List<Triple<String, AisleCategory, Pair<Int, Double>>>,
    ): List<ReceiptItem> =
        rows.mapIndexed { index, (name, category, amount) ->
            val (quantity, price) = amount
            ReceiptItem(
                id = id(receipt * 100 + index),
                name = name,
                normalizedName = name.lowercase(),
                emoji = category.emoji,
                category = category,
                quantity = quantity,
                unitPrice = price,
                totalPrice = quantity * price,
            )
        }

    private fun row(
        name: String,
        category: AisleCategory,
        quantity: Int,
        price: Double,
    ) = Triple(name, category, quantity to price)

    val superstore: Receipt =
        Receipt(
            id = id(1),
            storeName = "UI Test Superstore",
            storeAddress = "1 High Street, London",
            receiptDate = now.minusSeconds(DAY),
            subtotal = 35.14,
            tax = 7.03,
            total = 42.17,
            paymentMethod = "Apple Pay",
            notes = "Seeded for UI tests",
            createdAt = now.minusSeconds(DAY),
            estimatedTotalCalories = 4_820.0,
            nutritionDataAvailable = true,
            items =
                lines(
                    1,
                    listOf(
                        row("Semi Skimmed Milk 4 Pints", AisleCategory.DAIRY, 3, 1.45),
                        row("Clubcard Price Saving", AisleCategory.OTHER, 1, -1.50),
                        row("Carrier Bag", AisleCategory.HOUSEHOLD, 1, 0.0),
                        row(
                            "Tesco Finest Extra Mature West Country Farmhouse Cheddar Cheese Selection Pack With Crackers 400g",
                            AisleCategory.DAIRY,
                            1,
                            4.25,
                        ),
                        row("🍌 Bananas Loose", AisleCategory.PRODUCE, 6, 0.18),
                        row("Free Range Eggs 12 Pack", AisleCategory.DAIRY, 1, 3.10),
                        row("Wholemeal Bread 800g", AisleCategory.BAKERY, 2, 1.35),
                        row("Chicken Breast Fillets 650g", AisleCategory.MEAT_SEAFOOD, 1, 4.75),
                        row("Basmati Rice 1kg", AisleCategory.CANNED_PANTRY, 1, 2.10),
                        row("Penne Pasta 500g", AisleCategory.CANNED_PANTRY, 2, 0.75),
                        row("Salted Butter 250g", AisleCategory.DAIRY, 1, 2.29),
                        row("Red Onions 3 Pack", AisleCategory.PRODUCE, 1, 0.89),
                        row("Baking Potatoes 4 Pack", AisleCategory.PRODUCE, 1, 1.20),
                        row("Orange Juice Smooth 1L", AisleCategory.BEVERAGES, 1, 1.85),
                        row("Washing Up Liquid Lemon 433ml", AisleCategory.CLEANING, 1, 1.15),
                        row("Paracetamol Caplets 16", AisleCategory.HEALTH_PHARMACY, 1, 0.39),
                    ),
                ).let { it + it[EGGS] },
        )

    val cornerShop: Receipt =
        Receipt(
            id = id(2),
            storeName = "UI Test Corner Shop 🛒",
            receiptDate = now.minusSeconds(40 * DAY),
            total = 3.20,
            createdAt = now.minusSeconds(40 * DAY),
            items =
                lines(
                    2,
                    listOf(row("Whole Milk 1 Pint", AisleCategory.DAIRY, 2, 0.85), row("Daily Newspaper", AisleCategory.OTHER, 1, 1.50)),
                ),
        )

    val emptyReceipt: Receipt =
        Receipt(id = id(3), storeName = "UI Test Empty Receipt", receiptDate = now.minusSeconds(3 * DAY), total = 0.0, createdAt = now)

    /** Newest first, as the store gives them. */
    val receipts: List<Receipt> = listOf(superstore, emptyReceipt, cornerShop)

    /** The seed's three nutrition rows (250 kcal per 100 g each). */
    val nutrition: Map<String, NutritionCache> =
        listOf(
            NutritionCache(
                id(901),
                "semi skimmed milk 4 pints",
                caloriesPer100g = 250.0,
                proteinPer100g = 3.6,
                fatPer100g = 1.7,
                carbsPer100g = 4.8,
                nutriScore = NutriScore.B,
                novaGroup = 1,
                fetchedAt = now,
            ),
            NutritionCache(
                id(902),
                "wholemeal bread 800g",
                caloriesPer100g = 250.0,
                proteinPer100g = 9.0,
                fatPer100g = 2.5,
                carbsPer100g = 41.0,
                nutriScore = NutriScore.A,
                novaGroup = 3,
                fetchedAt = now,
            ),
            NutritionCache(
                id(903),
                "salted butter 250g",
                caloriesPer100g = 250.0,
                proteinPer100g = 0.6,
                fatPer100g = 82.0,
                carbsPer100g = 0.6,
                nutriScore = NutriScore.E,
                novaGroup = 2,
                fetchedAt = now,
            ),
        ).associateBy { it.normalizedItemName }

    val inputs: AnalyticsInputs = AnalyticsInputs(receipts = receipts)

    /**
     * Beyond iOS's seed (which has no cards, household or check-offs, so iOS shows those sections empty): a Clubcard
     * and a household of two credited on the receipts, another Superstore receipt a fortnight ago keyed as a scan
     * keys its lines ([ProductName.canonical]: the seed's keys keep their sizes), and milk and bread ticked off, for
     * the Points and Household sections and Shopping Frequency with figures. No iOS reference exists for these.
     */
    val clubcard: LoyaltyCard =
        LoyaltyCard(
            id(50),
            "Tesco Clubcard",
            "Tesco",
            accentColorHex = "#00539F",
            emoji = "🟦",
            pointsName = "Clubcard Points",
            createdAt =
                now.minusSeconds(
                    90 * DAY,
                ),
        )
    val you: HouseholdMember = HouseholdMember(id(60), "You", "🧑", "#2DD4BF", isCurrentUser = true, createdAt = now.minusSeconds(90 * DAY))
    val sam: HouseholdMember = HouseholdMember(id(61), "Sam", "👩", "#FF6B6B", createdAt = now.minusSeconds(80 * DAY))

    val richInputs: AnalyticsInputs
        get() {
            val rich =
                listOf(
                    superstore.copy(loyaltyCardId = clubcard.id, householdMemberId = you.id),
                    emptyReceipt.copy(householdMemberId = sam.id),
                    cornerShop.copy(loyaltyCardId = clubcard.id, householdMemberId = sam.id),
                    Receipt(
                        id = id(4),
                        storeName = "UI Test Superstore",
                        receiptDate = now.minusSeconds(15 * DAY),
                        total = 18.40,
                        loyaltyCardId = clubcard.id,
                        householdMemberId = you.id,
                        createdAt = now,
                        items =
                            lines(
                                4,
                                listOf(
                                    row("Semi Skimmed Milk 4 Pints", AisleCategory.DAIRY, 2, 1.30),
                                    row("Wholemeal Bread 800g", AisleCategory.BAKERY, 1, 1.20),
                                ),
                            ).map { it.copy(normalizedName = ProductName.canonical(it.name)) },
                    ),
                ).sortedByDescending { it.receiptDate }
            val ticks =
                listOf(1L, 8L, 15L, 22L).map { days ->
                    PurchaseRecord(
                        id(700 + days.toInt()),
                        "semi skimmed milk",
                        1.0,
                        "each",
                        now.minusSeconds(days * DAY),
                        listName = "Groceries",
                        emoji = "🥛",
                    )
                } +
                    listOf(1L, 15L).map { days ->
                        PurchaseRecord(
                            id(800 + days.toInt()),
                            "wholemeal bread",
                            1.0,
                            "each",
                            now.minusSeconds(
                                days * DAY,
                            ),
                            listName = "Groceries",
                            emoji = "🍞",
                        )
                    }
            return AnalyticsInputs(rich, listOf(clubcard), listOf(you, sam), trackedBaskets = 1, history = ticks)
        }

    /** The tab on [section] for [period] at [interval], worked out as the view model does at [now]. */
    fun state(
        section: AnalyticsSection,
        inputs: AnalyticsInputs = this.inputs,
        period: TimePeriod = TimePeriod.DEFAULT,
        interval: ChartInterval = ChartInterval.DEFAULT,
        lookupText: String = "",
    ): AnalyticsState {
        val data = AnalyticsSnapshot.section(section, period, inputs, nutrition, now, calendar)
        val series = AnalyticsSnapshot.series(section, period, interval, inputs, nutrition, now, calendar)
        return AnalyticsState(
            section = section,
            period = period,
            interval = interval,
            loaded = true,
            hasReceipts = inputs.receipts.isNotEmpty(),
            hasLoyaltyCards = inputs.cards.isNotEmpty(),
            trackedBaskets = inputs.trackedBaskets,
            sections = mapOf(section to data),
            series = series?.let { mapOf(section to it) }.orEmpty(),
            lookupText = lookupText,
            lookup = ItemLookup.of(lookupText, period, inputs, now, calendar),
        )
    }

    /** The Receipts screen over [receipts]. */
    fun receiptsState(receipts: List<Receipt> = this.receipts): ReceiptsState =
        ReceiptsState(
            loaded = true,
            all = receipts,
            shown = receipts,
            month = ReceiptsHistory.monthSummary(receipts, now, calendar),
        )
}

/**
 * The Analytics tab as the app draws it, with the style's tab bar (Native's is the shell's Material bar) and, with
 * [iPhoneSafeArea], 62 dp at the top and 34 dp at the foot for the iPhone 17 Pro's status bar and home indicator,
 * so content lines up with the iOS screenshots (Robolectric draws no system bars).
 */
@Composable
internal fun AnalyticsTabFrame(
    iPhoneSafeArea: Boolean = true,
    content: @Composable (tabBar: @Composable () -> Unit, modifier: Modifier) -> Unit,
) {
    Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
        if (iPhoneSafeArea) Spacer(Modifier.height(62.dp))
        content({ StyleTabBar(ClearlistTab.ANALYTICS, onSelect = {}) }, Modifier.weight(1f))
        if (ClearlistTheme.metrics.usesSystemTabBar) StyleTabBar(ClearlistTab.ANALYTICS, onSelect = {})
        if (iPhoneSafeArea) Spacer(Modifier.height(34.dp))
    }
}

/**
 * Shows [content] and makes sure its window has drawn it (the design system's `setContentForCapture`, M6b):
 * Robolectric sometimes leaves a Compose window that opens after another undrawn, and can keep showing the frame
 * drawn before a later scroll, so screenshots start where they are captured.
 */
internal fun ComposeContentTestRule.setContentForCapture(content: @Composable () -> Unit) {
    var view: View? = null
    setContent {
        view = LocalView.current
        content()
    }
    runOnUiThread { view?.invalidate() }
    waitForIdle()
}

/** A receipt's screen over the seed's UI Test Superstore, its nutrition from the seed's cache rows. */
internal object ReceiptSamples {
    fun detail(
        receipt: Receipt = AnalyticsSamples.superstore,
        card: LoyaltyCard? = null,
        shopper: HouseholdMember? = null,
    ): ReceiptDetailState =
        ReceiptDetailState(
            loaded = true,
            receipt = receipt,
            card = card,
            shopper = shopper,
            nutrition = ReceiptDetail.nutrition(receipt, AnalyticsSamples.nutrition),
        )
}
