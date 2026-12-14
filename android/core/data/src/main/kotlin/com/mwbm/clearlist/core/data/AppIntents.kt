package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.AiExport
import com.mwbm.clearlist.core.featureslogic.AppIntentHelpers
import com.mwbm.clearlist.core.featureslogic.ClearlistIntentError
import com.mwbm.clearlist.core.featureslogic.PackingListGenerator
import com.mwbm.clearlist.core.featureslogic.TravelImport
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.network.DeepLink
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * iOS's App Intents (`ios/Clearlist/AppIntents*.swift`, inventory §5.18), which Siri, Spotlight and the Shortcuts app
 * run: on Android a launcher shortcut or an App Action opens `clearlist://shortcut/<id>?…` ([DeepLink.Shortcut]) and
 * [ClearlistIntents] runs the intent. Each keeps iOS's title, its parameters by iOS's names, and iOS's permission rule:
 * the AI & Automation switches it needs ([permissions], all of them, each also needing the master switch) and the
 * action iOS's refusal names ([action]). iOS's hidden `ToggleItemIntent` (the widget's and Live Activity's ticks) isn't
 * one: Android's widget and shopping notification tick through `CompanionToggles` directly. IosIntentSourcesTest checks
 * every entry against the Swift files.
 */
public enum class AppIntent(
    /** iOS's type less "Intent": the shortcut's path (`clearlist://shortcut/AddToGroceryList`) and its shortcut id. */
    public val id: String,
    /** iOS `static let title`. */
    public val title: String,
    /** The switches iOS's `AISettings.require` checks, all needed; none for Start Shopping, which checks nothing. */
    public val permissions: List<AppSetting<Boolean>>,
    /** The action iOS's refusal names ("Adding items is turned off. …"); null when nothing is required. */
    public val action: String?,
    /** iOS's non-optional `@Parameter`s: a link without one of them runs nothing (Siri would ask for it). */
    public val required: List<String> = emptyList(),
    /** iOS's optional `@Parameter`s. */
    public val optional: List<String> = emptyList(),
    /** The App Shortcut's `shortTitle` (AppIntentsShortcutsProvider.swift), for the nine iOS gives Siri phrases. */
    public val shortTitle: String? = null,
    /** The App Shortcut's `systemImageName`. */
    public val systemImage: String? = null,
    /**
     * Inserts, checks off, creates list data, or hands data out (the analytics export). A new shortcut is confirmed
     * unless it is marked read-only. Read-only intents (Read Grocery List, Grocery Count, Start Shopping, and the
     * other reads) run with no confirmation sheet. Export Analytics Data is not one of those: it opens the share sheet.
     */
    public val writes: Boolean = true,
) {
    ADD_TO_GROCERY_LIST(
        "AddToGroceryList",
        "Add to Grocery List",
        listOf(AppSetting.AI_ADDING_ITEMS),
        "Adding items",
        required = listOf("itemNames"),
        shortTitle = "Add to Grocery List",
        systemImage = "cart.badge.plus",
        writes = true,
    ),
    READ_GROCERY_LIST(
        "ReadGroceryList",
        "Read Grocery List",
        listOf(AppSetting.AI_READING_LISTS),
        "Reading lists",
        shortTitle = "Read Grocery List",
        systemImage = "list.bullet",
        writes = false,
    ),
    GROCERY_COUNT(
        "GroceryCount",
        "Grocery List Count",
        listOf(AppSetting.AI_READING_LISTS),
        "Reading lists",
        shortTitle = "Grocery Count",
        systemImage = "number",
        writes = false,
    ),
    GROCERY_SPENDING(
        "GrocerySpending",
        "Grocery Spending",
        listOf(AppSetting.AI_READING_SPENDING),
        "Reading spending data",
        shortTitle = "Grocery Spending",
        systemImage = "banknote",
        writes = false,
    ),
    CHECK_OFF_ITEM(
        "CheckOffItem",
        "Check Off Item",
        listOf(AppSetting.AI_CHECKING_OFF),
        "Checking off items",
        required = listOf("itemName"),
        shortTitle = "Check Off Item",
        systemImage = "checkmark.circle",
        writes = true,
    ),
    START_SHOPPING(
        "StartShopping",
        "Start Shopping",
        emptyList(),
        null,
        shortTitle = "Start Shopping",
        systemImage = "cart",
        writes = false,
    ),
    CREATE_LIST(
        "CreateList",
        "Create List",
        listOf(AppSetting.AI_CREATING_LISTS),
        "Creating lists",
        required = listOf("listName"),
        optional = listOf("listType", "items"),
        shortTitle = "Create List",
        systemImage = "plus.rectangle.on.rectangle",
        writes = true,
    ),
    READ_LIST(
        "ReadList",
        "Read List",
        listOf(AppSetting.AI_READING_LISTS),
        "Reading lists",
        required = listOf("listName"),
        shortTitle = "Read List",
        systemImage = "list.bullet.rectangle",
        writes = false,
    ),
    GENERATE_PACKING_LIST(
        "GeneratePackingList",
        "Generate Packing List",
        listOf(AppSetting.AI_CREATING_LISTS),
        "Creating packing lists",
        required = listOf("destination"),
        optional = listOf("tripType", "days", "weather"),
        shortTitle = "Pack for Trip",
        systemImage = "suitcase.fill",
        writes = true,
    ),

    // iOS's other six have no Siri phrases ("still available in the Shortcuts app"); Android gives them App Actions.
    ADD_ITEMS_TO_LIST(
        "AddItemsToList",
        "Add Items to List",
        listOf(AppSetting.AI_ADDING_ITEMS),
        "Adding items",
        required = listOf("listName", "itemNames"),
        optional = listOf("recipeSource"),
        writes = true,
    ),
    CHECK_OFF_ITEMS(
        "CheckOffItems",
        "Check Off Items",
        listOf(AppSetting.AI_CHECKING_OFF),
        "Checking off items",
        required = listOf("listName", "itemNames"),
        writes = true,
    ),
    GET_LIST_SUMMARY(
        "GetListSummary",
        "Get List Summary",
        listOf(AppSetting.AI_READING_LISTS),
        "Reading lists",
        required = listOf("listName"),
        writes = false,
    ),
    GET_SPENDING_DATA(
        "GetSpendingData",
        "Get Spending Data",
        listOf(AppSetting.AI_READING_SPENDING),
        "Reading spending data",
        writes = false,
    ),
    GET_ITEM_PRICE_HISTORY(
        "GetItemPriceHistory",
        "Get Item Price History",
        listOf(AppSetting.AI_READING_SPENDING),
        "Reading spending data",
        required = listOf("itemName"),
        writes = false,
    ),
    GET_FULL_ANALYTICS_EXPORT(
        "GetFullAnalyticsExport",
        "Export Analytics Data",
        listOf(AppSetting.AI_READING_SPENDING, AppSetting.AI_READING_LISTS),
        "Full data export",
    ),
    GET_NUTRITION_PROFILE(
        "GetNutritionProfile",
        "Get Nutrition Profile",
        listOf(AppSetting.AI_READING_SPENDING),
        "Reading nutrition data",
        writes = false,
    ),
    ;

    /** The link that runs it with [parameters] (iOS's names; empty values left out). */
    public fun link(parameters: Map<String, String> = emptyMap()): String {
        val query =
            parameters
                .filterValues { it.isNotEmpty() }
                .entries
                .joinToString("&") { (name, value) -> "${encode(name)}=${encode(value)}" }
        return "clearlist://shortcut/$id" + if (query.isEmpty()) "" else "?$query"
    }

    public companion object {
        /** The intent a shortcut link names, ignoring case. */
        public fun of(name: String): AppIntent? = entries.firstOrNull { it.id.equals(name, ignoreCase = true) }

        // The charset by name: Android has `encode(String, Charset)` only from API 33 (`:compat:lint` checks).
        private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8.name()).replace("+", "%20")
    }
}

/** An intent and the parameters a link gave it. */
public data class AppIntentRequest(
    val intent: AppIntent,
    val parameters: Map<String, String> = emptyMap(),
) {
    /** A parameter's value, null when it wasn't given or was empty. */
    public operator fun get(name: String): String? = parameters[name]?.takeIf { it.isNotEmpty() }

    public companion object {
        /**
         * The request [link] makes: an intent the app knows with every required parameter given (as a link route
         * missing its own is no route); parameters the intent doesn't take are dropped.
         */
        public fun of(link: DeepLink.Shortcut): AppIntentRequest? {
            val intent = AppIntent.of(link.name) ?: return null
            if (intent.required.any { link.parameters[it].isNullOrEmpty() }) return null
            return AppIntentRequest(intent, link.parameters.filterKeys { it in intent.required || it in intent.optional })
        }
    }
}

/** What an intent answers (iOS `.result(dialog:)`, and `value:` for the AI export, which hands its JSON on). */
public data class IntentReply(
    val dialog: String,
    val value: String? = null,
)

/**
 * What the intents read (iOS's App Group snapshots, which the app republishes as its data changes): the lists as the
 * widget shows them, the spending summary, the AI export's receipt sections and the export itself. Android's intents
 * run in the app's process, so these are read from the stores when asked.
 */
public interface IntentData {
    /** iOS `readWidgetData` and `readGroceryListID`. */
    public suspend fun lists(): WidgetData

    /** iOS `readSpendingSummary`: null before there's one (iOS: until the app has published it). */
    public suspend fun spendingSummary(): AiExport.SpendingSummary?

    /** iOS `aiExportBlob()`'s spending, nutrition and price sections. */
    public suspend fun receiptSections(): AiExport.ReceiptSections?

    /** iOS `readAIExport`: the AI export's JSON. */
    public suspend fun aiExport(): String?
}

/** The changes intents make (iOS `ClearlistLocalAPI`, ServicesClearlistAPI.swift, which queues them for the app). */
public interface ClearlistLocalApi {
    /** [names] go onto [list] (iOS `addItems(to:items:recipeSource:)`, applied as `CompanionInboxApplier.processImports` does). */
    public suspend fun addItems(
        list: WidgetListSnapshot,
        names: List<String>,
        recipeSource: String?,
    )

    /** A new personal list (iOS `createList`, applied as `CompanionInboxApplier.processCreateLists` does). */
    public suspend fun createList(
        name: String,
        type: String,
        items: List<String>,
    )

    /**
     * Ticks the best unchecked match on [list] for each of [names] ([AppIntentHelpers.checkOffMatches]) and gives the
     * items matched, aligned with [names] (iOS `checkOff(_:in:)`).
     */
    public suspend fun checkOff(
        names: List<String>,
        list: WidgetListSnapshot,
    ): List<WidgetItemSnapshot?>

    /** A trip and its packing list (iOS `generatePackingList`, applied as `CompanionInboxApplier.processTravelImports` does). */
    public suspend fun generatePackingList(trip: TravelImport)

    /** Home opens the list (iOS writes `clearlist.openListID`). */
    public suspend fun openList(id: String)
}

/**
 * Runs iOS's App Intents ([AppIntent]) as iOS's `perform()` does, with iOS's words: each first checks its AI &
 * Automation switches (iOS `AISettings.require`, throwing [AiPermissionException]), then reads and changes the lists
 * through [data] and [api]. A refusal iOS throws is thrown ([AiPermissionException], [ClearlistIntentError],
 * [com.mwbm.clearlist.core.featureslogic.AppGroupInboxError]); one iOS answers with is the reply. Amounts are in
 * Settings ▸ Currency ([currency], iOS `asCurrency`); [joinNames] is the locale's list ("milk, eggs, and bread", iOS
 * `ListFormatter`).
 */
public class ClearlistIntents(
    private val ai: AiSettings,
    private val data: IntentData,
    private val api: ClearlistLocalApi,
    private val currency: () -> String,
    private val joinNames: (List<String>) -> String = AppIntentHelpers::englishList,
    private val locale: () -> Locale = Locale::getDefault,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    public suspend fun perform(request: AppIntentRequest): IntentReply {
        val intent = request.intent
        intent.action?.let { action -> ai.require(intent.permissions.all(ai::allows), action) }
        val dialog =
            when (intent) {
                AppIntent.ADD_TO_GROCERY_LIST -> addToGroceryList(request.value("itemNames"))
                AppIntent.READ_GROCERY_LIST -> readGroceryList()
                AppIntent.GROCERY_COUNT -> groceryCount()
                AppIntent.GROCERY_SPENDING -> grocerySpending()
                AppIntent.CHECK_OFF_ITEM -> checkOffItem(request.value("itemName"))
                AppIntent.START_SHOPPING -> startShopping()
                AppIntent.CREATE_LIST -> createList(request.value("listName"), request["listType"], request["items"])
                AppIntent.READ_LIST -> readList(request.value("listName"))
                AppIntent.GENERATE_PACKING_LIST ->
                    generatePackingList(request.value("destination"), request["tripType"], request["days"], request["weather"])
                AppIntent.ADD_ITEMS_TO_LIST ->
                    addItemsToList(
                        request.value("listName"),
                        request.value("itemNames"),
                        request["recipeSource"],
                    )
                AppIntent.CHECK_OFF_ITEMS -> checkOffItems(request.value("listName"), request.value("itemNames"))
                AppIntent.GET_LIST_SUMMARY -> getListSummary(request.value("listName"))
                AppIntent.GET_SPENDING_DATA -> getSpendingData()
                AppIntent.GET_ITEM_PRICE_HISTORY -> getItemPriceHistory(request.value("itemName"))
                AppIntent.GET_FULL_ANALYTICS_EXPORT -> return getFullAnalyticsExport()
                AppIntent.GET_NUTRITION_PROFILE -> getNutritionProfile()
            }
        return IntentReply(dialog)
    }

    /** A required parameter ([AppIntentRequest.of] only makes requests that have them). */
    private fun AppIntentRequest.value(name: String): String = parameters[name].orEmpty()

    /** Split names, refused whole when they are over the link caps. Nothing is truncated. */
    private fun cappedNames(text: String?): List<String> {
        val names = AppIntentHelpers.splitItemNames(text)
        if (!LinkConfirmationCopy.acceptableNames(names)) throw ClearlistIntentError.TooManyItems()
        return names
    }

    private fun money(value: Double): String = CurrencyFormat.asCurrency(value, currency(), locale())

    private fun spoken(names: List<String>): String = AppIntentHelpers.spokenList(names, joinNames)

    /**
     * "1 item", "3 items": iOS's automatic grammar agreement (`^[\(n) item](inflect: true)`, `spokenItems` in
     * AppIntentsGroceryHelpers.swift:51), in English as the replies are. [noun] takes an "s" (item, purchase, receipt, shop).
     */
    private fun counted(
        count: Int,
        noun: String,
    ): String = if (count == 1) "1 $noun" else "$count ${noun}s"

    /** iOS AddToGroceryListIntent. */
    private suspend fun addToGroceryList(itemNames: String): String {
        val list = AppIntentHelpers.grocerySnapshot(data.lists(), writable = true)
        val names = cappedNames(itemNames)
        if (names.isEmpty()) throw ClearlistIntentError.NoItems()
        api.addItems(list, names, null)
        api.openList(list.id)
        val countStr = if (names.size == 1) names[0] else "${names.size} items"
        return "Added $countStr to ${list.emoji} ${list.name}."
    }

    /** iOS ReadGroceryListIntent. */
    private suspend fun readGroceryList(): String {
        val snapshot = AppIntentHelpers.grocerySnapshot(data.lists())
        api.openList(snapshot.id)
        val unchecked = snapshot.items.filter { !it.isChecked }
        if (unchecked.isEmpty()) return "Your grocery list is empty. Nothing left to get!"
        return "You have ${counted(unchecked.size, "item")}: ${spoken(unchecked.map { it.name })}."
    }

    /** iOS GroceryCountIntent. */
    private suspend fun groceryCount(): String {
        val snapshot = AppIntentHelpers.grocerySnapshot(data.lists())
        val unchecked = snapshot.items.count { !it.isChecked }
        val total = snapshot.items.size
        return when {
            // "All 1 item are" doesn't agree, so one item says it its own way.
            unchecked == 0 && total == 1 -> "Your 1 item is checked off. You're all done!"
            unchecked == 0 && total > 0 -> "All $total items are checked off. You're all done!"
            total == 0 -> "Your grocery list is empty."
            else -> "You have ${counted(unchecked, "item")} left on your grocery list."
        }
    }

    /** iOS GrocerySpendingIntent. */
    private suspend fun grocerySpending(): String {
        val summary = data.spendingSummary() ?: return "No spending data available yet. Open ClearList and scan some receipts first."
        val shops = counted(summary.thisMonthTripCount, "shop")
        return "You've spent ${money(summary.thisMonthTotal)} on groceries this month across $shops."
    }

    /** iOS CheckOffItemIntent. */
    private suspend fun checkOffItem(itemName: String): String {
        val snapshot = AppIntentHelpers.grocerySnapshot(data.lists(), writable = true)
        if (!LinkConfirmationCopy.acceptableNames(listOf(itemName))) throw ClearlistIntentError.TooManyItems()
        val item = api.checkOff(listOf(itemName), snapshot).firstOrNull()
        api.openList(snapshot.id)
        if (item == null) return "I couldn't find \"$itemName\" on your grocery list."
        return "Checked off ${item.emoji} ${item.name}."
    }

    /** iOS StartShoppingIntent: Home opens the grocery list, for the person to tap Start Shopping. */
    private suspend fun startShopping(): String {
        val list = AppIntentHelpers.grocerySnapshot(data.lists())
        api.openList(list.id)
        return "Opening ${list.emoji} ${list.name}. Tap Start Shopping to begin!"
    }

    /** iOS CreateListIntent. */
    private suspend fun createList(
        listName: String,
        listType: String?,
        items: String?,
    ): String {
        val itemNames = cappedNames(items)
        api.createList(listName, listType ?: "general", itemNames)
        val countStr = if (itemNames.isEmpty()) "" else " with ${counted(itemNames.size, "item")}"
        return "Creating $listName$countStr. Open ClearList to see it."
    }

    /** iOS ReadListIntent: a list not found is the answer. */
    private suspend fun readList(listName: String): String {
        val list =
            try {
                AppIntentHelpers.listSnapshot(listName, data.lists().lists)
            } catch (e: ClearlistIntentError) {
                return e.message.orEmpty()
            }
        val unchecked = list.items.filter { !it.isChecked }
        if (unchecked.isEmpty()) return "${list.emoji} ${list.name} is all done! ${counted(list.checkedCount, "item")} checked off."
        return "${list.emoji} ${list.name} — ${counted(unchecked.size, "item")} remaining: ${spoken(unchecked.map { it.name })}."
    }

    /**
     * iOS GeneratePackingListIntent: [days] (7 when not given, or not a number) is kept to the generator's range, so
     * the reply states the trip length planned; the trip runs from now, its kind and weather read leniently later.
     */
    private suspend fun generatePackingList(
        destination: String,
        tripType: String?,
        days: String?,
        weather: String?,
    ): String {
        val range = PackingListGenerator.dayRange
        val asked = days?.toDoubleOrNull()?.let(AppIntentHelpers::spokenInt) ?: 7L
        val numDays = asked.coerceIn(range.first.toLong(), range.last.toLong()).toInt()
        val start = clock()
        val end = start.atZone(zone()).plusDays(numDays.toLong()).toInstant()
        api.generatePackingList(
            TravelImport(
                destination = destination,
                startDate = start,
                endDate = end,
                tripTypeRaw = tripType ?: "general",
                weatherCategoryRaw = weather ?: "mild",
                rawText = "AI-generated packing list for $destination",
            ),
        )
        return "Generating a $numDays-day packing list for $destination. Open ClearList to see it."
    }

    /** iOS AddItemsToListIntent. */
    private suspend fun addItemsToList(
        listName: String,
        itemNames: String,
        recipeSource: String?,
    ): String {
        val list = AppIntentHelpers.listSnapshot(listName, data.lists().lists, writable = true)
        val names = cappedNames(itemNames)
        if (names.isEmpty()) throw ClearlistIntentError.NoItems()
        val recipe = recipeSource?.takeIf { it.isNotEmpty() }
        api.addItems(list, names, recipe)
        val countStr = if (names.size == 1) "1 item" else "${names.size} items"
        val suffix = recipe?.let { " from $it" }.orEmpty()
        return "Added $countStr$suffix to ${list.emoji} ${list.name}. Open ClearList to see them."
    }

    /** iOS CheckOffItemsIntent: a list not found, or no names, is the answer. */
    private suspend fun checkOffItems(
        listName: String,
        itemNames: String,
    ): String {
        val list =
            try {
                AppIntentHelpers.listSnapshot(listName, data.lists().lists, writable = true)
            } catch (e: ClearlistIntentError) {
                return e.message.orEmpty()
            }
        val names = cappedNames(itemNames)
        if (names.isEmpty()) return "${ClearlistIntentError.NoItems().message} Say the items to check off, separated by commas."
        val matches = api.checkOff(names, list)
        val checked = names.zip(matches).filter { it.second != null }.map { it.first }
        val notFound = names.zip(matches).filter { it.second == null }.map { it.first }
        var msg = ""
        if (checked.isNotEmpty()) msg += "Checked off ${checked.joinToString(", ")}."
        if (notFound.isNotEmpty()) msg += " Couldn't find: ${notFound.joinToString(", ")}."
        return SwiftText.trimmedOfSpaces(msg)
    }

    /** iOS GetListSummaryIntent. */
    private suspend fun getListSummary(listName: String): String {
        val list =
            try {
                AppIntentHelpers.listSnapshot(listName, data.lists().lists)
            } catch (e: ClearlistIntentError) {
                return e.message.orEmpty()
            }
        val pct = AppIntentHelpers.spokenInt(list.progress * 100)
        return "${list.emoji} ${list.name}: ${counted(list.totalCount, "item")} total, ${list.checkedCount} done ($pct% complete)."
    }

    /** iOS GetSpendingDataIntent: the top three categories when the export has them. */
    private suspend fun getSpendingData(): String {
        val summary = data.spendingSummary() ?: return "No spending data available. Scan some receipts in ClearList first."
        var msg =
            "This month: ${money(summary.thisMonthTotal)} across ${counted(summary.thisMonthTripCount, "shop")}. " +
                "Last month: ${money(summary.lastMonthTotal)}."
        val cats =
            data
                .receiptSections()
                ?.categoryBreakdown
                ?.take(3)
                .orEmpty()
        if (cats.isNotEmpty()) {
            msg +=
                " Top categories: ${cats.joinToString(
                    ", ",
                ) { "${it.category.displayName} (${AppIntentHelpers.spokenInt(it.percentage)}%)" }}."
        }
        return msg
    }

    /** iOS GetItemPriceHistoryIntent: the export keys products by their lower-cased names. */
    private suspend fun getItemPriceHistory(itemName: String): String {
        val prices =
            data
                .receiptSections()
                ?.itemPriceHistories
                ?.get(itemName.lowercase())
                ?.map { it.price }
                .orEmpty()
        val min = prices.minOrNull()
        val max = prices.maxOrNull()
        if (min == null || max == null) return "No price history found for \"$itemName\". Scan receipts in ClearList to track prices."
        val avg = prices.fold(0.0, Double::plus) / prices.size
        return "$itemName: average ${money(avg)}, range ${money(min)}–${money(max)} over ${counted(prices.size, "purchase")}."
    }

    /** iOS GetFullAnalyticsExportIntent: the JSON is the value, for whatever comes next (Android: the share sheet). */
    private suspend fun getFullAnalyticsExport(): IntentReply {
        val json =
            data.aiExport()?.takeIf { it.isNotEmpty() }
                ?: return IntentReply("No export data available. Open ClearList to sync your data.", "")
        return IntentReply("Export ready — ${json.toByteArray(Charsets.UTF_8).size} bytes of structured data.", json)
    }

    /** iOS GetNutritionProfileIntent: amounts are said as whole numbers that never trap. */
    private suspend fun getNutritionProfile(): String {
        val profile =
            data.receiptSections()?.nutrition
                ?: return "No nutrition data available. Scan receipts in ClearList so it can analyse your purchases."
        val cal = AppIntentHelpers.spokenInt(profile.avgCaloriesPerShop)
        val p = AppIntentHelpers.spokenInt(profile.totalProtein)
        val c = AppIntentHelpers.spokenInt(profile.totalCarbs)
        val f = AppIntentHelpers.spokenInt(profile.totalFat)
        val receipts = counted(profile.receiptCount, "receipt")
        return "On average, $cal calories per shop. In total, ${p}g protein, ${c}g carbs and ${f}g fat across $receipts."
    }
}
