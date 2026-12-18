package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AiExport
import com.mwbm.clearlist.core.featureslogic.AppIntentHelpers
import com.mwbm.clearlist.core.featureslogic.ClearlistIntentError
import com.mwbm.clearlist.core.featureslogic.TravelImport
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS IntentPerformTests' view-only cases (AP1): what an intent does with a list the person can only read, over the
 * same scripted lists as [ClearlistIntentsTest]. iOS's queued writes are [Api]'s recorded calls.
 */
class ClearlistIntentsViewOnlyPortTest {
    private val settings = InMemoryAppSettings()
    private val ai = AiSettings(settings)

    private fun item(name: String) =
        WidgetItemSnapshot(id = "i-$name", name = name, emoji = "🛒", quantity = 1.0, unit = "each", isChecked = false)

    private fun list(
        name: String,
        readOnly: Boolean = false,
        items: List<WidgetItemSnapshot> = emptyList(),
    ) = WidgetListSnapshot(
        id = "id-$name",
        name = name,
        emoji = "🛒",
        accentColorHex = "#34C759",
        isPinned = false,
        items = items,
        accountScope = "alice",
        isReadOnly = readOnly,
    )

    private class Data(
        var lists: WidgetData,
    ) : IntentData {
        override suspend fun lists() = lists

        override suspend fun spendingSummary(): AiExport.SpendingSummary? = null

        override suspend fun receiptSections(): AiExport.ReceiptSections? = null

        override suspend fun aiExport(): String? = null
    }

    private class Api : ClearlistLocalApi {
        val added = mutableListOf<Triple<String, List<String>, String?>>()
        val ticked = mutableListOf<String>()

        override suspend fun addItems(
            list: WidgetListSnapshot,
            names: List<String>,
            recipeSource: String?,
        ) {
            added += Triple(list.id, names, recipeSource)
        }

        override suspend fun createList(
            name: String,
            type: String,
            items: List<String>,
        ) = Unit

        override suspend fun checkOff(
            names: List<String>,
            list: WidgetListSnapshot,
        ): List<WidgetItemSnapshot?> =
            AppIntentHelpers.checkOffMatches(names, list).also { matches ->
                ticked +=
                    matches.mapNotNull { it?.name }
            }

        override suspend fun generatePackingList(trip: TravelImport) = Unit

        override suspend fun openList(id: String) = Unit
    }

    private val api = Api()

    private suspend fun intents(vararg lists: WidgetListSnapshot): ClearlistIntents {
        ai.set(AiSettings.MASTER, true)
        return ClearlistIntents(
            ai,
            Data(WidgetData(lists.toList(), "")),
            api,
            { settings[AppSetting.CURRENCY_CODE] },
            locale = { Locale.UK },
            clock = { Instant.parse("2026-10-30T09:41:00Z") },
            zone = { ZoneId.of("UTC") },
        )
    }

    private suspend fun ClearlistIntents.say(
        intent: AppIntent,
        vararg parameters: Pair<String, String>,
    ): String = perform(AppIntentRequest(intent, parameters.toMap())).dialog

    @Test
    fun `read list reads a view only list`() =
        runTest {
            val intents =
                intents(
                    list("Shared", readOnly = true, items = listOf(item("Tea"), item("Jam"))),
                    list("Pantry", readOnly = true, items = listOf(item("Salt"))),
                )
            assertEquals("🛒 Shared — 2 items remaining: Tea and Jam.", intents.say(AppIntent.READ_LIST, "listName" to "Shared"))
            // One item is said in the singular (iOS recommended change 1.10).
            assertEquals("🛒 Pantry — 1 item remaining: Salt.", intents.say(AppIntent.READ_LIST, "listName" to "Pantry"))
        }

    @Test
    fun `add items refuses view only enqueues once`() =
        runTest {
            val intents = intents(list("Shared", readOnly = true), list("Groceries"))
            assertFailsWith<ClearlistIntentError> {
                intents.say(
                    AppIntent.ADD_ITEMS_TO_LIST,
                    "listName" to "Shared",
                    "itemNames" to "milk",
                )
            }
            assertTrue(api.added.isEmpty())

            assertEquals(
                "Added 3 items from Pancakes to 🛒 Groceries. Open ClearList to see them.",
                intents.say(
                    AppIntent.ADD_ITEMS_TO_LIST,
                    "listName" to "groceries",
                    "itemNames" to "milk, eggs and bread",
                    "recipeSource" to "Pancakes",
                ),
            )
            assertEquals(1, api.added.size)
            assertEquals("id-Groceries", api.added[0].first)
            assertEquals(listOf("milk", "eggs", "bread"), api.added[0].second)
            assertEquals("Pancakes", api.added[0].third)

            assertEquals(
                "Added 1 item to 🛒 Groceries. Open ClearList to see them.",
                intents.say(AppIntent.ADD_ITEMS_TO_LIST, "listName" to "groceries", "itemNames" to "salt", "recipeSource" to ""),
            )
            assertNull(api.added.last().third)
            assertEquals(2, api.added.size)
        }

    @Test
    fun `check off item refuses a view only grocery list`() =
        runTest {
            val intents = intents(list("Groceries", readOnly = true, items = listOf(item("Milk"))))
            assertFailsWith<ClearlistIntentError> { intents.say(AppIntent.CHECK_OFF_ITEM, "itemName" to "Milk") }
            assertTrue(api.ticked.isEmpty())
        }
}
