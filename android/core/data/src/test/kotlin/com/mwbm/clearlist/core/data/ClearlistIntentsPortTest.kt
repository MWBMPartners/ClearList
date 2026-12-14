package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AiExport
import com.mwbm.clearlist.core.featureslogic.ClearlistIntentError
import com.mwbm.clearlist.core.featureslogic.TravelImport
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import kotlinx.coroutines.test.runTest
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * iOS `IntentPerformTests` (ClearlistTests/IntentPerformTests.swift) for what a refused intent leaves behind: an intent that needs a
 * synced list says so and writes nothing; one given no names throws and writes nothing. And the counts the replies say, one item in
 * the singular (iOS recommended change 1.10). Over the intents' own fakes, as [ClearlistIntentsTest] has them; AI & Automation is on.
 */
class ClearlistIntentsPortTest {
    private val settings = InMemoryAppSettings()
    private val ai = AiSettings(settings)

    private class Data(
        var lists: WidgetData,
    ) : IntentData {
        override suspend fun lists() = lists

        override suspend fun spendingSummary(): AiExport.SpendingSummary? = null

        override suspend fun receiptSections(): AiExport.ReceiptSections? = null

        override suspend fun aiExport(): String? = null
    }

    /** What reached the queue iOS would have written. */
    private class Api : ClearlistLocalApi {
        var writes = 0

        override suspend fun addItems(
            list: WidgetListSnapshot,
            names: List<String>,
            recipeSource: String?,
        ) {
            writes += 1
        }

        override suspend fun createList(
            name: String,
            type: String,
            items: List<String>,
        ) {
            writes += 1
        }

        override suspend fun checkOff(
            names: List<String>,
            list: WidgetListSnapshot,
        ): List<WidgetItemSnapshot?> {
            writes += 1
            return emptyList()
        }

        override suspend fun generatePackingList(trip: TravelImport) {
            writes += 1
        }

        override suspend fun openList(id: String) {
            writes += 1
        }
    }

    private fun item(
        name: String,
        checked: Boolean = false,
    ) = WidgetItemSnapshot(id = "i-$name", name = name, emoji = "🛒", quantity = 1.0, unit = "each", isChecked = checked)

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

    private val data = Data(WidgetData.EMPTY)
    private val api = Api()
    private val intents = ClearlistIntents(ai, data, api, { "GBP" }, locale = { Locale.UK })

    private suspend fun run(
        intent: AppIntent,
        vararg parameters: Pair<String, String>,
    ) = intents.perform(AppIntentRequest(intent, parameters.toMap()))

    private suspend fun say(
        intent: AppIntent,
        vararg parameters: Pair<String, String>,
    ) = run(intent, *parameters).dialog

    @Test
    fun readListSpeaksRemainingOrDone() =
        runTest {
            ai.set(AiSettings.MASTER, true)
            data.lists =
                WidgetData(
                    listOf(
                        list("Done", items = listOf(item("A", checked = true), item("B", checked = true))),
                        list("Blank"),
                        list("One", items = listOf(item("Salt"))),
                    ),
                    "",
                )
            assertEquals("🛒 Done is all done! 2 items checked off.", say(AppIntent.READ_LIST, "listName" to "Done"))
            // An empty list has nothing unchecked, so it reads as finished.
            assertEquals("🛒 Blank is all done! 0 items checked off.", say(AppIntent.READ_LIST, "listName" to "Blank"))
            assertEquals("🛒 One — 1 item remaining: Salt.", say(AppIntent.READ_LIST, "listName" to "One"))
        }

    @Test
    fun listSummarySpeaksTheCounts() =
        runTest {
            ai.set(AiSettings.MASTER, true)
            data.lists =
                WidgetData(
                    listOf(
                        list("Mix", items = listOf(item("a", checked = true), item("b"), item("c"))),
                        list("One", items = listOf(item("x"))),
                        list("Empty"),
                    ),
                    "",
                )
            assertEquals("🛒 Mix: 3 items total, 1 done (33% complete).", say(AppIntent.GET_LIST_SUMMARY, "listName" to "Mix"))
            assertEquals("🛒 Empty: 0 items total, 0 done (0% complete).", say(AppIntent.GET_LIST_SUMMARY, "listName" to "Empty"))
            assertEquals("🛒 One: 1 item total, 0 done (0% complete).", say(AppIntent.GET_LIST_SUMMARY, "listName" to "One"))
        }

    @Test
    fun groceryCountSpeaksLeftDoneOrEmpty() =
        runTest {
            ai.set(AiSettings.MASTER, true)

            fun groceries(vararg items: WidgetItemSnapshot) = WidgetData(listOf(list("Groceries", items = items.toList())), "")
            data.lists = groceries(item("a"), item("b"), item("c", checked = true))
            assertEquals("You have 2 items left on your grocery list.", say(AppIntent.GROCERY_COUNT))
            data.lists = groceries(item("a", checked = true), item("b", checked = true))
            assertEquals("All 2 items are checked off. You're all done!", say(AppIntent.GROCERY_COUNT))
            data.lists = groceries()
            assertEquals("Your grocery list is empty.", say(AppIntent.GROCERY_COUNT))
            data.lists = groceries(item("a"))
            assertEquals("You have 1 item left on your grocery list.", say(AppIntent.GROCERY_COUNT))
            data.lists = groceries(item("a", checked = true))
            assertEquals("Your 1 item is checked off. You're all done!", say(AppIntent.GROCERY_COUNT))
        }

    @Test
    fun createListQueuesTheListAndSpeaksTheCount() =
        runTest {
            ai.set(AiSettings.MASTER, true)
            assertEquals("Creating Camping. Open ClearList to see it.", say(AppIntent.CREATE_LIST, "listName" to "Camping"))
            assertEquals(
                "Creating Party with 2 items. Open ClearList to see it.",
                say(AppIntent.CREATE_LIST, "listName" to "Party", "listType" to "todo", "items" to "cake, candles"),
            )
            assertEquals(
                "Creating Gift with 1 item. Open ClearList to see it.",
                say(AppIntent.CREATE_LIST, "listName" to "Gift", "listType" to "todo", "items" to "card"),
            )
            assertEquals(3, api.writes)
        }

    @Test
    fun groceryIntentsNeedASyncedList() =
        runTest {
            ai.set(AiSettings.MASTER, true)
            assertFailsWith<ClearlistIntentError> { run(AppIntent.GROCERY_COUNT) }
            val none = assertFailsWith<ClearlistIntentError> { run(AppIntent.READ_GROCERY_LIST) }
            assertEquals("No grocery list found. Open ClearList first to sync your lists.", none.message)
            data.lists = WidgetData(listOf(list("Trip", readOnly = true)), "")
            val viewOnly = assertFailsWith<ClearlistIntentError> { run(AppIntent.ADD_TO_GROCERY_LIST, "itemNames" to "milk") }
            assertEquals("Your lists are view-only, so nothing was changed. Open ClearList to refresh your access.", viewOnly.message)
            assertEquals(0, api.writes, "Nothing was queued")
        }

    @Test
    fun addItemsWithNoNamesThrowsAndWritesNothing() =
        runTest {
            ai.set(AiSettings.MASTER, true)
            data.lists = WidgetData(listOf(list("Groceries")), "")
            val refused =
                assertFailsWith<ClearlistIntentError.NoItems> {
                    run(AppIntent.ADD_ITEMS_TO_LIST, "listName" to "Groceries", "itemNames" to " , ,")
                }
            assertEquals("No item names were provided.", refused.message)
            assertTrue(api.writes == 0)
        }
}
