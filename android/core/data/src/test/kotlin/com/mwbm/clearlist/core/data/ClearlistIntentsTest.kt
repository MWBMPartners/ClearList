package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AiExport
import com.mwbm.clearlist.core.featureslogic.Analytics
import com.mwbm.clearlist.core.featureslogic.AppGroupInboxError
import com.mwbm.clearlist.core.featureslogic.AppIntentHelpers
import com.mwbm.clearlist.core.featureslogic.CategorySpend
import com.mwbm.clearlist.core.featureslogic.ClearlistIntentError
import com.mwbm.clearlist.core.featureslogic.TravelImport
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetSnapshots
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.DeepLink
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * iOS's App Intents as Android's launcher shortcuts and App Actions run them (ios/Clearlist/AppIntents*.swift): each
 * intent's AI & Automation rule, which switches it needs and the action its refusal names, exactly iOS's; and each
 * intent's replies in iOS's words, over the widget's lists, a spending summary and the AI export's sections. Amounts in
 * pounds (en-GB); 09:41 UTC on 30 October 2026.
 */
class ClearlistIntentsTest {
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val settings = InMemoryAppSettings()
    private val ai = AiSettings(settings)

    private fun item(
        name: String,
        emoji: String = "",
        checked: Boolean = false,
    ) = WidgetItemSnapshot(id = "id-$name", name = name, emoji = emoji, quantity = 1.0, unit = "each", isChecked = checked)

    private val groceries =
        WidgetListSnapshot(
            id = "G",
            name = "Groceries",
            emoji = "🛒",
            accentColorHex = "#34C759",
            isPinned = true,
            items = listOf(item("Milk", "🥛"), item("Eggs", "🥚", checked = true), item("Bread")),
            accountScope = "alice",
            isReadOnly = false,
        )
    private val party =
        groceries.copy(
            id = "P",
            name = "Party",
            emoji = "🎉",
            isPinned = false,
            items = listOf(item("Cake"), item("Balloons")),
            isReadOnly = true,
        )
    private val weekend =
        groceries.copy(
            id = "K",
            name = "Weekend away",
            emoji = "🧳",
            isPinned = false,
            items = listOf(item("Socks", checked = true), item("Passport", checked = true)),
        )

    private class Data(
        var lists: WidgetData,
        var summary: AiExport.SpendingSummary? = null,
        var sections: AiExport.ReceiptSections? = null,
        var export: String? = null,
    ) : IntentData {
        override suspend fun lists() = lists

        override suspend fun spendingSummary() = summary

        override suspend fun receiptSections() = sections

        override suspend fun aiExport() = export
    }

    /** The changes, as iOS's queue would get them; check-off matches as iOS's `ClearlistLocalAPI` does. */
    private class Api : ClearlistLocalApi {
        val added = mutableListOf<Triple<String, List<String>, String?>>()
        val created = mutableListOf<Triple<String, String, List<String>>>()
        val ticked = mutableListOf<String>()
        val trips = mutableListOf<TravelImport>()
        val opened = mutableListOf<String>()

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
        ) {
            created += Triple(name, type, items)
        }

        override suspend fun checkOff(
            names: List<String>,
            list: WidgetListSnapshot,
        ): List<WidgetItemSnapshot?> =
            AppIntentHelpers.checkOffMatches(names, list).also { matches ->
                ticked +=
                    matches.mapNotNull { it?.name }
            }

        override suspend fun generatePackingList(trip: TravelImport) {
            trips += trip
        }

        override suspend fun openList(id: String) {
            opened += id
        }
    }

    private val summary = AiExport.SpendingSummary(42.5, 30.0, 12.0, 3, "GBP", now)
    private val data = Data(WidgetData(listOf(groceries, party, weekend), "G"), summary)
    private val api = Api()
    private val intents =
        ClearlistIntents(ai, data, api, {
            settings[AppSetting.CURRENCY_CODE]
        }, locale = { Locale.UK }, clock = { now }, zone = { ZoneId.of("UTC") })

    private suspend fun aiOn() = ai.set(AiSettings.MASTER, true)

    private suspend fun run(
        intent: AppIntent,
        vararg parameters: Pair<String, String>,
    ): IntentReply = intents.perform(AppIntentRequest(intent, parameters.toMap()))

    private suspend fun say(
        intent: AppIntent,
        vararg parameters: Pair<String, String>,
    ): String = run(intent, *parameters).dialog

    /** Each intent with what it needs said. */
    private fun asked(intent: AppIntent): AppIntentRequest =
        AppIntentRequest(
            intent,
            mapOf(
                "itemNames" to "milk",
                "itemName" to "milk",
                "listName" to "Groceries",
                "destination" to "Lisbon",
            ).filterKeys { it in intent.required },
        )

    // The permission rule

    /** iOS's `AISettings.require(…, for:)` in each intent's `perform()`: the switches it needs and the action named. */
    private val iosRules: Map<String, Pair<Set<AppSetting<Boolean>>, String>?> =
        mapOf(
            "AddToGroceryList" to (setOf(AppSetting.AI_ADDING_ITEMS) to "Adding items"),
            "AddItemsToList" to (setOf(AppSetting.AI_ADDING_ITEMS) to "Adding items"),
            "ReadGroceryList" to (setOf(AppSetting.AI_READING_LISTS) to "Reading lists"),
            "GroceryCount" to (setOf(AppSetting.AI_READING_LISTS) to "Reading lists"),
            "ReadList" to (setOf(AppSetting.AI_READING_LISTS) to "Reading lists"),
            "GetListSummary" to (setOf(AppSetting.AI_READING_LISTS) to "Reading lists"),
            "GrocerySpending" to (setOf(AppSetting.AI_READING_SPENDING) to "Reading spending data"),
            "GetSpendingData" to (setOf(AppSetting.AI_READING_SPENDING) to "Reading spending data"),
            "GetItemPriceHistory" to (setOf(AppSetting.AI_READING_SPENDING) to "Reading spending data"),
            "GetNutritionProfile" to (setOf(AppSetting.AI_READING_SPENDING) to "Reading nutrition data"),
            "GetFullAnalyticsExport" to (setOf(AppSetting.AI_READING_SPENDING, AppSetting.AI_READING_LISTS) to "Full data export"),
            "CreateList" to (setOf(AppSetting.AI_CREATING_LISTS) to "Creating lists"),
            "GeneratePackingList" to (setOf(AppSetting.AI_CREATING_LISTS) to "Creating packing lists"),
            "CheckOffItem" to (setOf(AppSetting.AI_CHECKING_OFF) to "Checking off items"),
            "CheckOffItems" to (setOf(AppSetting.AI_CHECKING_OFF) to "Checking off items"),
            // Opens the app on the grocery list: no switch.
            "StartShopping" to null,
        )

    @Test
    fun `each intent needs iOS's switches`() {
        assertEquals(iosRules.keys, AppIntent.entries.map { it.id }.toSet())
        for (intent in AppIntent.entries) {
            val rule = iosRules.getValue(intent.id)
            assertEquals(rule?.first.orEmpty(), intent.permissions.toSet(), intent.id)
            assertEquals(rule?.second, intent.action, intent.id)
        }
    }

    /** What running [request] is refused with now, or null when it runs. */
    private suspend fun refusal(request: AppIntentRequest): String? =
        try {
            intents.perform(request)
            null
        } catch (e: AiPermissionException) {
            e.message
        }

    @Test
    fun `with AI and Automation off every intent but Start Shopping is refused, in iOS's words`() =
        runTest {
            for (intent in AppIntent.entries) {
                val expected =
                    if (intent.action ==
                        null
                    ) {
                        null
                    } else {
                        "AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation."
                    }
                assertEquals(expected, refusal(asked(intent)), intent.id)
            }
        }

    @Test
    fun `each switch an intent needs refuses it alone, naming its action`() =
        runTest {
            aiOn()
            for (intent in AppIntent.entries) {
                for (permission in intent.permissions) {
                    for (switch in AiSettings.PERMISSIONS) ai.set(switch, switch != permission)
                    assertEquals(
                        "${intent.action} is turned off. Enable it in ClearList Settings → AI & Automation.",
                        refusal(asked(intent)),
                        "${intent.id} without ${permission.key}",
                    )
                }
            }
        }

    @Test
    fun `the switches an intent doesn't need never stop it`() =
        runTest {
            aiOn()
            for (intent in AppIntent.entries) {
                for (switch in AiSettings.PERMISSIONS) ai.set(switch, switch in intent.permissions)
                assertNull(refusal(asked(intent)), intent.id)
            }
        }

    @Test
    fun `a refused intent changes nothing`() =
        runTest {
            assertFailsWith<AiPermissionException> { run(AppIntent.ADD_TO_GROCERY_LIST, "itemNames" to "milk") }
            assertFailsWith<AiPermissionException> { run(AppIntent.CHECK_OFF_ITEMS, "listName" to "Groceries", "itemNames" to "milk") }
            assertFailsWith<AiPermissionException> { run(AppIntent.CREATE_LIST, "listName" to "Weekend") }
            assertFailsWith<AiPermissionException> { run(AppIntent.GENERATE_PACKING_LIST, "destination" to "Lisbon") }
            assertTrue(api.added.isEmpty() && api.ticked.isEmpty() && api.created.isEmpty() && api.trips.isEmpty())
        }

    // Requests

    @Test
    fun `a link names an intent ignoring case, needs its required parameters and keeps only its own`() {
        val add = DeepLink.Shortcut("addtogrocerylist", mapOf("itemNames" to "milk", "listName" to "Party"))
        assertEquals(AppIntentRequest(AppIntent.ADD_TO_GROCERY_LIST, mapOf("itemNames" to "milk")), AppIntentRequest.of(add))
        assertNull(AppIntentRequest.of(DeepLink.Shortcut("AddToGroceryList", emptyMap())))
        assertNull(AppIntentRequest.of(DeepLink.Shortcut("AddToGroceryList", mapOf("itemNames" to ""))))
        assertNull(AppIntentRequest.of(DeepLink.Shortcut("ToggleItem", mapOf("listID" to "G"))))
        assertEquals(AppIntentRequest(AppIntent.START_SHOPPING), AppIntentRequest.of(DeepLink.Shortcut("StartShopping", emptyMap())))
        val pack = AppIntentRequest.of(DeepLink.Shortcut("GeneratePackingList", mapOf("destination" to "Lisbon", "days" to "5")))
        assertEquals("5", pack?.get("days"))
        assertNull(pack?.get("weather"))
    }

    @Test
    fun `an intent's link carries its parameters and reads back as the same request`() {
        val link =
            AppIntent.ADD_ITEMS_TO_LIST.link(
                mapOf(
                    "listName" to "Weekend away",
                    "itemNames" to "sun cream & hats",
                    "recipeSource" to "",
                ),
            )
        assertEquals("clearlist://shortcut/AddItemsToList?listName=Weekend%20away&itemNames=sun%20cream%20%26%20hats", link)
        val route = DeepLink.parse(link) as DeepLink.Shortcut
        assertEquals(
            AppIntentRequest(AppIntent.ADD_ITEMS_TO_LIST, mapOf("listName" to "Weekend away", "itemNames" to "sun cream & hats")),
            AppIntentRequest.of(route),
        )
        assertEquals("clearlist://shortcut/StartShopping", AppIntent.START_SHOPPING.link())
    }

    // Replies

    @Test
    fun `add to grocery list adds to the primary list it can change`() =
        runTest {
            aiOn()
            assertEquals("Added 2 items to 🛒 Groceries.", say(AppIntent.ADD_TO_GROCERY_LIST, "itemNames" to "milk and eggs"))
            assertEquals("Added jam to 🛒 Groceries.", say(AppIntent.ADD_TO_GROCERY_LIST, "itemNames" to "jam"))
            assertEquals(
                listOf(Triple<String, List<String>, String?>("G", listOf("milk", "eggs"), null), Triple("G", listOf("jam"), null)),
                api.added,
            )
            val none = assertFailsWith<ClearlistIntentError.NoItems> { run(AppIntent.ADD_TO_GROCERY_LIST, "itemNames" to " , ") }
            assertEquals("No item names were provided.", none.message)
            data.lists = WidgetData(listOf(party), "")
            assertFailsWith<ClearlistIntentError.NoWritableList> { run(AppIntent.ADD_TO_GROCERY_LIST, "itemNames" to "milk") }
        }

    @Test
    fun `read grocery list and its count say what's left`() =
        runTest {
            aiOn()
            assertEquals("You have 2 items: Milk and Bread.", say(AppIntent.READ_GROCERY_LIST))
            assertEquals("You have 2 items left on your grocery list.", say(AppIntent.GROCERY_COUNT))
            data.lists = WidgetData(listOf(weekend), "K")
            assertEquals("Your grocery list is empty. Nothing left to get!", say(AppIntent.READ_GROCERY_LIST))
            assertEquals("All 2 items are checked off. You're all done!", say(AppIntent.GROCERY_COUNT))
            data.lists = WidgetData(listOf(weekend.copy(items = emptyList())), "K")
            assertEquals("Your grocery list is empty.", say(AppIntent.GROCERY_COUNT))
            data.lists = WidgetData.EMPTY
            val none = assertFailsWith<ClearlistIntentError.NoGroceryList> { run(AppIntent.READ_GROCERY_LIST) }
            assertEquals("No grocery list found. Open ClearList first to sync your lists.", none.message)
        }

    /**
     * Crossing out (design §7, D3): the intents read the widget's snapshot, which leaves crossed-out items out
     * (`WidgetSnapshots.of`, iOS `ContentView.widgetSnapshots`), so Siri's and the shortcuts' replies never count or name one.
     */
    @Test
    fun `replies never count or name a crossed-out item`() =
        runTest {
            aiOn()
            val list = ClearList(name = "Groceries", emoji = "🛒", listType = ListType.GROCERY, isSharedRemotely = false)
            val items =
                listOf(
                    ListItem(name = "Milk", sortOrder = 0),
                    ListItem(name = "Cheese", sortOrder = 1).withCrossedOut(true, null, now),
                    ListItem(name = "Bread", sortOrder = 2, isChecked = true),
                )
            data.lists = WidgetSnapshots.of(listOf(list), mapOf(list.key to items), emptyMap(), "alice", list.id.toString())
            // One item is said in the singular (iOS recommended change 1.10).
            assertEquals("You have 1 item: Milk.", say(AppIntent.READ_GROCERY_LIST))
            assertEquals("You have 1 item left on your grocery list.", say(AppIntent.GROCERY_COUNT))
            assertEquals("🛒 Groceries — 1 item remaining: Milk.", say(AppIntent.READ_LIST, "listName" to "Groceries"))
            assertEquals("I couldn't find \"Cheese\" on your grocery list.", say(AppIntent.CHECK_OFF_ITEM, "itemName" to "Cheese"))
            data.lists =
                WidgetSnapshots.of(listOf(list), mapOf(list.key to items.drop(1)), emptyMap(), "alice", list.id.toString())
            assertEquals("Your 1 item is checked off. You're all done!", say(AppIntent.GROCERY_COUNT))
        }

    @Test
    fun `read lists of more than ten names say how many more`() =
        runTest {
            aiOn()
            data.lists = WidgetData(listOf(groceries.copy(items = (1..12).map { item("item$it") })), "G")
            assertEquals(
                "You have 12 items: item1, item2, item3, item4, item5, item6, item7, item8, item9, and item10, and 2 more.",
                say(AppIntent.READ_GROCERY_LIST),
            )
        }

    @Test
    fun `grocery spending is this month's total and trips`() =
        runTest {
            aiOn()
            assertEquals("You've spent £42.50 on groceries this month across 3 shops.", say(AppIntent.GROCERY_SPENDING))
            data.summary = summary.copy(thisMonthTotal = 8.0, thisMonthTripCount = 1)
            assertEquals("You've spent £8.00 on groceries this month across 1 shop.", say(AppIntent.GROCERY_SPENDING))
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            assertEquals("You've spent €8.00 on groceries this month across 1 shop.", say(AppIntent.GROCERY_SPENDING))
            data.summary = null
            assertEquals("No spending data available yet. Open ClearList and scan some receipts first.", say(AppIntent.GROCERY_SPENDING))
        }

    @Test
    fun `check off item ticks the best match on the grocery list`() =
        runTest {
            aiOn()
            assertEquals("Checked off 🥛 Milk.", say(AppIntent.CHECK_OFF_ITEM, "itemName" to "milk"))
            // An item with no emoji of its own: iOS's words, with its two spaces.
            assertEquals("Checked off  Bread.", say(AppIntent.CHECK_OFF_ITEM, "itemName" to "bre"))
            assertEquals("I couldn't find \"cheese\" on your grocery list.", say(AppIntent.CHECK_OFF_ITEM, "itemName" to "cheese"))
            // A ticked item isn't matched.
            assertEquals("I couldn't find \"eggs\" on your grocery list.", say(AppIntent.CHECK_OFF_ITEM, "itemName" to "eggs"))
            assertEquals(listOf("Milk", "Bread"), api.ticked)
        }

    @Test
    fun `start shopping opens the grocery list, with AI and Automation off too`() =
        runTest {
            val reply = run(AppIntent.START_SHOPPING)
            assertEquals("Opening 🛒 Groceries. Tap Start Shopping to begin!", reply.dialog)
            assertNull(reply.value)
            assertEquals(listOf("G"), api.opened)
            // A view-only list can be opened.
            data.lists = WidgetData(listOf(party), "")
            assertEquals("Opening 🎉 Party. Tap Start Shopping to begin!", say(AppIntent.START_SHOPPING))
            data.lists = WidgetData.EMPTY
            assertFailsWith<ClearlistIntentError.NoGroceryList> { run(AppIntent.START_SHOPPING) }
        }

    @Test
    fun `create list makes the list named, of the type given or general, with its items`() =
        runTest {
            aiOn()
            assertEquals(
                "Creating Camping with 2 items. Open ClearList to see it.",
                say(AppIntent.CREATE_LIST, "listName" to "Camping", "listType" to "Packing", "items" to "tent and torch"),
            )
            assertEquals("Creating Chores. Open ClearList to see it.", say(AppIntent.CREATE_LIST, "listName" to "Chores"))
            assertEquals(
                listOf(Triple("Camping", "Packing", listOf("tent", "torch")), Triple("Chores", "general", emptyList())),
                api.created,
            )
            // One item is said in the singular (iOS recommended change 1.10).
            assertEquals(
                "Creating Gift with 1 item. Open ClearList to see it.",
                say(AppIntent.CREATE_LIST, "listName" to "Gift", "items" to "card"),
            )
        }

    @Test
    fun `read list and its summary find the list by name, and say so when there's none`() =
        runTest {
            aiOn()
            assertEquals("🎉 Party — 2 items remaining: Cake and Balloons.", say(AppIntent.READ_LIST, "listName" to "party"))
            assertEquals("🧳 Weekend away is all done! 2 items checked off.", say(AppIntent.READ_LIST, "listName" to "weekend"))
            assertEquals(
                "No list named 'gifts' found. Available: 🛒 Groceries, 🎉 Party, 🧳 Weekend away",
                say(AppIntent.READ_LIST, "listName" to "gifts"),
            )
            assertEquals("🛒 Groceries: 3 items total, 1 done (33% complete).", say(AppIntent.GET_LIST_SUMMARY, "listName" to "Groceries"))
            assertEquals("🧳 Weekend away: 2 items total, 2 done (100% complete).", say(AppIntent.GET_LIST_SUMMARY, "listName" to "away"))
            assertEquals(
                "No list named 'x' found. Available: 🛒 Groceries, 🎉 Party, 🧳 Weekend away",
                say(
                    AppIntent.GET_LIST_SUMMARY,
                    "listName" to "x",
                ),
            )
        }

    @Test
    fun `generate packing list plans the days asked for, kept to one to sixty, from now`() =
        runTest {
            aiOn()
            assertEquals(
                "Generating a 5-day packing list for Lisbon. Open ClearList to see it.",
                say(AppIntent.GENERATE_PACKING_LIST, "destination" to "Lisbon", "days" to "5", "tripType" to "beach", "weather" to "warm"),
            )
            assertEquals(
                TravelImport("Lisbon", now, Instant.parse("2026-11-04T09:41:00Z"), "beach", "warm", "AI-generated packing list for Lisbon"),
                api.trips.last(),
            )
            assertEquals(
                "Generating a 7-day packing list for Oslo. Open ClearList to see it.",
                say(
                    AppIntent.GENERATE_PACKING_LIST,
                    "destination" to "Oslo",
                ),
            )
            assertEquals(
                TravelImport("Oslo", now, Instant.parse("2026-11-06T09:41:00Z"), "general", "mild", "AI-generated packing list for Oslo"),
                api.trips.last(),
            )
            assertEquals(
                "Generating a 60-day packing list for Rome. Open ClearList to see it.",
                say(AppIntent.GENERATE_PACKING_LIST, "destination" to "Rome", "days" to "90"),
            )
            assertEquals(
                "Generating a 1-day packing list for Rome. Open ClearList to see it.",
                say(AppIntent.GENERATE_PACKING_LIST, "destination" to "Rome", "days" to "0"),
            )
            // Assistant's numbers can come as decimals; something that isn't a number is the default.
            assertEquals(
                "Generating a 3-day packing list for Rome. Open ClearList to see it.",
                say(
                    AppIntent.GENERATE_PACKING_LIST,
                    "destination" to "Rome",
                    "days" to "3.0",
                ),
            )
            assertEquals(
                "Generating a 7-day packing list for Rome. Open ClearList to see it.",
                say(
                    AppIntent.GENERATE_PACKING_LIST,
                    "destination" to "Rome",
                    "days" to "few",
                ),
            )
        }

    @Test
    fun `add items to list adds to a named list the user can change, from the recipe named`() =
        runTest {
            aiOn()
            assertEquals(
                "Added 1 item from Beach day to 🧳 Weekend away. Open ClearList to see them.",
                say(AppIntent.ADD_ITEMS_TO_LIST, "listName" to "weekend", "itemNames" to "sunscreen", "recipeSource" to "Beach day"),
            )
            assertEquals(
                "Added 2 items to 🛒 Groceries. Open ClearList to see them.",
                say(AppIntent.ADD_ITEMS_TO_LIST, "listName" to "groceries", "itemNames" to "tea, jam"),
            )
            assertEquals(
                listOf<Triple<String, List<String>, String?>>(
                    Triple("K", listOf("sunscreen"), "Beach day"),
                    Triple("G", listOf("tea", "jam"), null),
                ),
                api.added,
            )
            // Party is view-only, so it isn't one of the lists to add to.
            val missing =
                assertFailsWith<ClearlistIntentError.ListNotFound> {
                    run(
                        AppIntent.ADD_ITEMS_TO_LIST,
                        "listName" to "party",
                        "itemNames" to "cake",
                    )
                }
            assertEquals("No list named 'party' found. Available: 🛒 Groceries, 🧳 Weekend away", missing.message)
            assertFailsWith<ClearlistIntentError.NoItems> {
                run(
                    AppIntent.ADD_ITEMS_TO_LIST,
                    "listName" to "groceries",
                    "itemNames" to ";",
                )
            }
        }

    @Test
    fun `check off items says which it ticked and which it couldn't find`() =
        runTest {
            aiOn()
            assertEquals(
                "Checked off milk. Couldn't find: cheese.",
                say(AppIntent.CHECK_OFF_ITEMS, "listName" to "groceries", "itemNames" to "milk, cheese"),
            )
            assertEquals("Couldn't find: cheese.", say(AppIntent.CHECK_OFF_ITEMS, "listName" to "groceries", "itemNames" to "cheese"))
            assertEquals(
                "No list named 'party' found. Available: 🛒 Groceries, 🧳 Weekend away",
                say(AppIntent.CHECK_OFF_ITEMS, "listName" to "party", "itemNames" to "cake"),
            )
            assertEquals(
                "No item names were provided. Say the items to check off, separated by commas.",
                say(AppIntent.CHECK_OFF_ITEMS, "listName" to "groceries", "itemNames" to " , "),
            )
            assertEquals(listOf("Milk"), api.ticked)
        }

    private fun sections(
        categories: List<CategorySpend> = emptyList(),
        prices: Map<String, List<AiExport.PricePoint>> = emptyMap(),
        nutrition: Analytics.NutritionSummary? = null,
    ) = AiExport.ReceiptSections(summary, categories, emptyList(), nutrition, emptyList(), prices)

    @Test
    fun `get spending data adds last month and the top three categories`() =
        runTest {
            aiOn()
            data.summary = summary.copy(thisMonthTripCount = 1)
            assertEquals("This month: £42.50 across 1 shop. Last month: £30.00.", say(AppIntent.GET_SPENDING_DATA))
            data.sections =
                sections(
                    listOf(
                        CategorySpend(AisleCategory.PRODUCE, 20.0, 40.9),
                        CategorySpend(AisleCategory.DAIRY, 15.0, 30.0),
                        CategorySpend(AisleCategory.BAKERY, 10.0, 20.0),
                        CategorySpend(AisleCategory.SNACKS, 5.0, 9.1),
                    ),
                )
            assertEquals(
                "This month: £42.50 across 1 shop. Last month: £30.00. Top categories: Produce (40%), Dairy & Eggs (30%), Bakery (20%).",
                say(AppIntent.GET_SPENDING_DATA),
            )
            data.summary = summary
            assertTrue(say(AppIntent.GET_SPENDING_DATA).startsWith("This month: £42.50 across 3 shops."))
            data.summary = null
            assertEquals("No spending data available. Scan some receipts in ClearList first.", say(AppIntent.GET_SPENDING_DATA))
        }

    @Test
    fun `item price history is the average and range of a product's prices`() =
        runTest {
            aiOn()
            val day = Instant.parse("2026-10-01T00:00:00Z")
            data.sections = sections(prices = mapOf("milk" to listOf(1.10, 1.30, 1.20).map { AiExport.PricePoint(day, it) }))
            assertEquals(
                "Milk: average £1.20, range £1.10–£1.30 over 3 purchases.",
                say(AppIntent.GET_ITEM_PRICE_HISTORY, "itemName" to "Milk"),
            )
            // One purchase is said in the singular (iOS recommended change 1.10).
            data.sections = sections(prices = mapOf("milk" to listOf(AiExport.PricePoint(day, 1.10))))
            assertEquals(
                "Milk: average £1.10, range £1.10–£1.10 over 1 purchase.",
                say(AppIntent.GET_ITEM_PRICE_HISTORY, "itemName" to "Milk"),
            )
            data.sections = sections(prices = mapOf("milk" to listOf(1.10, 1.30, 1.20).map { AiExport.PricePoint(day, it) }))
            assertEquals(
                "No price history found for \"cheese\". Scan receipts in ClearList to track prices.",
                say(AppIntent.GET_ITEM_PRICE_HISTORY, "itemName" to "cheese"),
            )
            data.sections = null
            assertEquals(
                "No price history found for \"Milk\". Scan receipts in ClearList to track prices.",
                say(AppIntent.GET_ITEM_PRICE_HISTORY, "itemName" to "Milk"),
            )
        }

    @Test
    fun `the full export's JSON is the value, with its size in bytes`() =
        runTest {
            aiOn()
            data.export = """{"note":"café"}"""
            val reply = run(AppIntent.GET_FULL_ANALYTICS_EXPORT)
            assertEquals("""{"note":"café"}""", reply.value)
            assertEquals("Export ready — 16 bytes of structured data.", reply.dialog)
            data.export = null
            assertEquals(
                IntentReply("No export data available. Open ClearList to sync your data.", ""),
                run(AppIntent.GET_FULL_ANALYTICS_EXPORT),
            )
        }

    @Test
    fun `the nutrition profile is said in whole numbers that never trap`() =
        runTest {
            aiOn()
            data.sections = sections(nutrition = Analytics.NutritionSummary(1234.9, 50.2, 300.7, 80.0, emptyMap(), emptyMap(), 4))
            assertEquals(
                "On average, 1234 calories per shop. In total, 50g protein, 300g carbs and 80g fat across 4 receipts.",
                say(AppIntent.GET_NUTRITION_PROFILE),
            )
            data.sections =
                sections(
                    nutrition = Analytics.NutritionSummary(Double.NaN, Double.POSITIVE_INFINITY, 1e300, -0.5, emptyMap(), emptyMap(), 1),
                )
            assertEquals(
                "On average, 0 calories per shop. In total, ${Long.MAX_VALUE}g protein, ${Long.MAX_VALUE}g carbs and 0g fat " +
                    "across 1 receipt.",
                say(AppIntent.GET_NUTRITION_PROFILE),
            )
            data.sections = sections()
            assertEquals(
                "No nutrition data available. Scan receipts in ClearList so it can analyse your purchases.",
                say(AppIntent.GET_NUTRITION_PROFILE),
            )
        }

    @Test
    fun `an inbox refusal from the changes is the intent's own`() =
        runTest {
            aiOn()
            val refusing =
                object : ClearlistLocalApi by api {
                    override suspend fun checkOff(
                        names: List<String>,
                        list: WidgetListSnapshot,
                    ): List<WidgetItemSnapshot?> = throw AppGroupInboxError.AccountChanged()
                }
            val other = ClearlistIntents(ai, data, refusing, { "GBP" })
            try {
                other.perform(AppIntentRequest(AppIntent.CHECK_OFF_ITEM, mapOf("itemName" to "milk")))
                fail("expected the account change")
            } catch (e: AppGroupInboxError.AccountChanged) {
                assertEquals("Your ClearList account changed. Reopen this action and try again.", e.message)
            }
        }
}
