package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AiExport
import com.mwbm.clearlist.core.featureslogic.AppGroupInboxError
import com.mwbm.clearlist.core.featureslogic.AppIntentHelpers
import com.mwbm.clearlist.core.featureslogic.ClearlistIntentError
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.TravelDetection
import com.mwbm.clearlist.core.featureslogic.TravelImport
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import kotlinx.coroutines.flow.first
import java.time.Instant

/**
 * What the intents read, from the stores when asked (iOS republishes App Group snapshots as the data changes): the
 * widget's lists for the account signed in now ([WidgetLists]), and the spending summary, receipt sections and AI
 * export as [AiDataExport] makes them. The summary is always there, so iOS's "No spending data available yet" (nothing
 * published before the app's first run) never applies.
 */
public class StoreIntentData(
    private val widgetLists: WidgetLists,
    private val export: AiDataExport,
) : IntentData {
    override suspend fun lists(): WidgetData = widgetLists.data.first()

    override suspend fun spendingSummary(): AiExport.SpendingSummary = export.spendingSummary()

    override suspend fun receiptSections(): AiExport.ReceiptSections = export.receiptSections()

    override suspend fun aiExport(): String = export.export()
}

/**
 * The intents' changes, made at once in the app's process where iOS queues them in its App Group for the app to apply
 * (ServicesClearlistAPI.swift, ServicesCompanionInbox.swift:73-203), with the rules the app applies them by: items as a shared
 * item arrives ([ShareImports.addItems]: the person's emoji, the aisle, the remembered amount, after the last item); a
 * tick as the widget's ([CompanionToggles], purchase history kept); a trip and its packing list as from the share
 * sheet ([ShareImports.createPackingList]); a new personal list as iOS's `CompanionInboxApplier.processCreateLists` makes one. A change
 * goes only to the account the lists were read for (iOS `mutationScope`). Use from the main thread.
 */
public class StoreClearlistLocalApi(
    private val shares: ShareImports,
    private val toggles: CompanionToggles,
    private val repository: ListRepository,
    private val emoji: RememberedEmoji,
    private val settings: AppSettings,
    private val auth: AuthClient,
    private val clock: () -> Instant = Instant::now,
) : ClearlistLocalApi {
    override suspend fun addItems(
        list: WidgetListSnapshot,
        names: List<String>,
        recipeSource: String?,
    ) {
        when (shares.addItems(list.id, list.accountScope.orEmpty(), names, recipeSource)) {
            ShareResult.AccountChanged -> throw AppGroupInboxError.AccountChanged()
            // No list the account can change is left (it went the moment it was read).
            ShareResult.NoList -> throw ClearlistIntentError.NoWritableList()
            is ShareResult.Added, is ShareResult.Redirected -> Unit
        }
    }

    /**
     * iOS `CompanionInboxApplier.processCreateLists`: the type read leniently ("To-do" is a to-do list, anything else a general one), its
     * emoji, iOS's blue, and the items in the order given, each with the person's emoji for its name and the aisle.
     */
    override suspend fun createList(
        name: String,
        type: String,
        items: List<String>,
    ) {
        val listType = TravelDetection.lenient(type, ListType.entries) { it.raw } ?: ListType.GENERAL
        val now = clock()
        val list =
            ClearList(
                name = name,
                listType = listType,
                emoji = listType.defaultEmoji,
                accentColorHex = "#007AFF",
                createdAt = now,
                updatedAt = now,
            )
        val remembered = emoji.remembered()
        val made =
            items.mapIndexed { index, itemName ->
                val (itemEmoji, category) = EmojiMemory.listItemStyle(itemName, remembered)
                ListItem(name = itemName, emoji = itemEmoji, category = category, sortOrder = index, createdAt = now)
            }
        repository.createList(list, made)
    }

    override suspend fun checkOff(
        names: List<String>,
        list: WidgetListSnapshot,
    ): List<WidgetItemSnapshot?> {
        val matches = AppIntentHelpers.checkOffMatches(names, list)
        val scope = list.accountScope?.takeIf { it == auth.accountScope } ?: throw AppGroupInboxError.AccountChanged()
        for (match in matches.filterNotNull()) toggles.toggle(list.id, match.id, targetChecked = true, accountScope = scope)
        return matches
    }

    override suspend fun generatePackingList(trip: TravelImport) {
        shares.createPackingList(trip)
    }

    override suspend fun openList(id: String) {
        settings.set(AppSetting.OPEN_LIST_ID, id)
    }
}
