package com.mwbm.clearlist.feature.shopping

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.PromptWindow
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.CombinedShoppingContent
import com.mwbm.clearlist.core.featureslogic.CombinedShoppingSession
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ShoppingChoice
import com.mwbm.clearlist.core.featureslogic.ShoppingModeContent
import com.mwbm.clearlist.core.featureslogic.ShoppingSnapshot
import com.mwbm.clearlist.core.featureslogic.ShoppingSummary
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * The iOS style gallery's Groceries (ios/Clearlist/UtilitiesStyleGallery.swift), as the references in
 * docs/ios-reference/components show it in shopping mode: Milk to get in Dairy & Eggs; Sourdough, Bananas and Eggs
 * collected in that order. `shopping-basket` adds what tools/ios_gallery_shopping.patch seeds: prices, a £40 budget,
 * Milk's 2 L and "Semi-skimmed", Bananas' 1 kg, and a confident route through produce, the bakery and dairy.
 */
object ShoppingSamples {
    val NOW: Instant = Instant.parse("2026-10-28T09:41:00Z")

    val groceries =
        ClearList(
            id = testId(1),
            name = "Groceries",
            listType = ListType.GROCERY,
            emoji = "🛒",
            accentColorHex = "#34C759",
            isPinned = true,
            createdAt = NOW,
            updatedAt = NOW.minusSeconds(51 * 60),
        )

    /** Added a minute apart; the three collected ticked one after the other, as the gallery seeds them. */
    val items: List<ListItem> =
        listOf(
            "Milk" to AisleCategory.DAIRY,
            "Sourdough" to AisleCategory.BAKERY,
            "Bananas" to AisleCategory.PRODUCE,
            "Eggs" to AisleCategory.DAIRY,
        ).mapIndexed { index, (name, category) ->
            val checked = name != "Milk"
            ListItem(
                id = testId(10 + index),
                name = name,
                category = category,
                sortOrder = index,
                isChecked = checked,
                checkedAt = if (checked) NOW.minusSeconds(60L - index) else null,
                createdAt = NOW.minusSeconds((51L + 4 - index) * 60),
            )
        }

    /** `shopping-basket`'s prices, amounts and notes. */
    val pricedItems: List<ListItem> =
        items.map {
            when (it.name) {
                "Milk" -> it.copy(estimatedPrice = 1.45, quantity = 2.0, unit = "L", notes = "Semi-skimmed")
                "Sourdough" -> it.copy(estimatedPrice = 2.40)
                "Bananas" -> it.copy(estimatedPrice = 1.10, quantity = 1.0, unit = "kg")
                else -> it.copy(estimatedPrice = 2.95)
            }
        }

    val route = LearnedStoreLayout("groceries", listOf("produce", "bakery", "dairy"), 0.9, 3, NOW)

    /** A bigger shop with chosen emoji, notes and amounts across three aisles (no iOS reference). */
    val emojiItems: List<ListItem> =
        listOf(
            ListItem(id = testId(30), name = "Bananas", emoji = "🍌", category = AisleCategory.PRODUCE, quantity = 6.0, sortOrder = 0),
            ListItem(
                id = testId(31),
                name = "Spinach",
                emoji = "🥬",
                category = AisleCategory.PRODUCE,
                notes = "Baby leaves",
                sortOrder = 1,
            ),
            ListItem(id = testId(32), name = "Sourdough", emoji = "🍞", category = AisleCategory.BAKERY, sortOrder = 2),
            ListItem(
                id = testId(33),
                name = "Milk",
                emoji = "🥛",
                category = AisleCategory.DAIRY,
                quantity = 2.0,
                unit = "L",
                sortOrder = 3,
            ),
        )
    val emojiRemembered: Map<String, String> = mapOf("bananas" to "🍌", "spinach" to "🥬", "sourdough" to "🍞", "milk" to "🥛")

    const val ME = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    /** Groceries shared with this user as an editor. */
    val sharedGroceries: ClearList = groceries.copy(isSharedRemotely = true, sharedAccountScope = ME, shareRole = ShareRole.EDITOR)

    fun state(
        list: ClearList = groceries,
        items: List<ListItem> = ShoppingSamples.items,
        learned: LearnedStoreLayout? = null,
        flashing: Set<UUID> = emptySet(),
        summary: ShoppingSummary? = null,
        told: Boolean = false,
        remembered: Map<String, String> = emptyMap(),
    ): ShoppingModeState =
        ShoppingModeState(
            loaded = true,
            content = ShoppingModeContent.of(list, items, learned = learned, flashing = flashing),
            isGone = false,
            summary = summary,
            isFinished = false,
            toldEveryone = told,
            tellingEveryone = false,
            keepScreenOn = true,
            currencyCode = CurrencyFormat.DEFAULT_CODE,
            rememberedEmoji = remembered,
        )

    fun startState(
        list: ClearList = groceries,
        items: List<ListItem> = ShoppingSamples.items,
    ): StartShoppingState = StartShoppingState(loaded = true, list = list, items = items, isGone = false)

    /** What tools/ios_gallery_combined.patch adds: a second grocery list, Party, with Milk, Crisps and Lemonade. */
    val party =
        ClearList(
            id = testId(2),
            name = "Party",
            listType = ListType.GROCERY,
            emoji = "🎉",
            accentColorHex = "#AF52DE",
            createdAt = NOW,
            updatedAt = NOW.minusSeconds(30 * 60),
        )

    val partyItems: List<ListItem> =
        listOf("Milk" to AisleCategory.DAIRY, "Crisps" to AisleCategory.SNACKS, "Lemonade" to AisleCategory.BEVERAGES).mapIndexed {
            index,
            (name, category),
            ->
            ListItem(
                id = testId(20 + index),
                name = name,
                category = category,
                sortOrder = index,
                createdAt =
                    NOW.minusSeconds(
                        (30L + 3 - index) * 60,
                    ),
            )
        }

    /** iOS `combine-two-*`: Groceries' sheet with Party under Combine With, chosen. */
    fun combineState(
        selected: Boolean = true,
        combinable: List<ShoppingChoice> = listOf(ShoppingChoice(party, partyItems.size)),
    ): StartShoppingState =
        startState().copy(
            combinable = combinable,
            selectedIds = setOf(groceries.id) + if (selected) combinable.map { it.list.id } else emptyList(),
        )

    /**
     * iOS `combined-*`: Groceries and Party shopped together, Crisps collected during the shop (Groceries' Sourdough,
     * Bananas and Eggs were collected before it, so they're not part of it).
     */
    fun combinedState(
        lists: List<Pair<ClearList, List<ListItem>>> = listOf(groceries to items, party to partyItems),
        collect: List<String> = listOf("Crisps"),
        summary: Boolean = false,
        flashing: Set<String> = emptySet(),
    ): CombinedShoppingState {
        var snapshot = ShoppingSnapshot(lists.map { it.first }, lists.associate { (list, rows) -> list.id to rows })
        val session = CombinedShoppingSession(snapshot.lists, snapshot.items)
        for (name in collect) {
            val row = session.allItems(snapshot).first { it.name == name }
            val ticked = session.check(row, snapshot, "Sam", NOW).associateBy { it.id }
            snapshot = snapshot.copy(items = snapshot.items.mapValues { (_, rows) -> rows.map { ticked[it.id] ?: it } })
        }
        return CombinedShoppingState(
            loaded = true,
            content = CombinedShoppingContent.of(session, snapshot, flashing = flashing, locale = Locale.UK),
            isGone = false,
            showsSummary = summary,
            isFinished = false,
            keepScreenOn = true,
            rememberedEmoji = emptyMap(),
        )
    }
}

/** Shopping mode drawn in place over an iPhone 17 Pro's screen: 62 dp for its status bar, 34 for its home indicator. */
@Composable
internal fun Phone(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) { content() }
}

/**
 * Shows [content] in [style], light or [dark], and makes sure its window has drawn it (the design system's
 * `setContentForCapture`, M6b): Robolectric sometimes leaves a Compose window that opens after another undrawn.
 */
internal fun ComposeContentTestRule.showForCapture(
    style: ClearlistStyle,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { Phone(content) } }
}

/** An iPhone 17 Pro's screen in dp (402 × 874 pt), at 1.5×, in British English as the iOS references were taken. */
internal const val IPHONE_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"

/** Prompts drawn in place over a dim, centred as a dialog window centres them (Robolectric can't settle a field in one). */
internal val CenteredPrompts: PromptWindow =
    PromptWindow { _, content ->
        // A dialog window keeps its platform width's margins on a phone: the emulator's alert is 78% of the screen.
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)).padding(horizontal = 45.dp),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
