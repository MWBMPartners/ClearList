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
 * synced list says so and writes nothing; one given no names throws and writes nothing. Over the intents' own fakes, as
 * [ClearlistIntentsTest] has them; AI & Automation is on.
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

    private fun list(
        name: String,
        readOnly: Boolean = false,
    ) = WidgetListSnapshot(
        id = "id-$name",
        name = name,
        emoji = "🛒",
        accentColorHex = "#34C759",
        isPinned = false,
        items = emptyList(),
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
