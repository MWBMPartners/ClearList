package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.PackingListGenerator
import com.mwbm.clearlist.core.featureslogic.RecipeImport
import com.mwbm.clearlist.core.featureslogic.ShareList
import com.mwbm.clearlist.core.featureslogic.TravelImport
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId

/** The lists a share can go to and the grocery list among them (iOS `AppGroupService.readLists`, `readGroceryListID`). */
public data class ShareDestinations(
    val lists: List<ShareList>,
    val groceryId: String,
)

/** How adding a share's items went. */
public sealed interface ShareResult {
    /** Added to the list chosen. */
    public data class Added(
        val list: ClearList,
        val items: List<ListItem>,
    ) : ShareResult

    /**
     * The list chosen was deleted, archived or made view-only meanwhile: added to the primary list instead (iOS's
     * "Added to {list}" notice, `ContentView.drainCompanionInbox`, ContentView.swift:501-505).
     */
    public data class Redirected(
        val list: ClearList,
        val items: List<ListItem>,
    ) : ShareResult

    /** No list to add to. */
    public data object NoList : ShareResult

    /** Another account signed in since the share sheet read its lists (iOS `AppGroupInboxError.accountChanged`). */
    public data object AccountChanged : ShareResult
}

/**
 * Items and travel bookings shared from another app (iOS ClearlistShare: `ShareView` queues them in the App Group, and
 * the app applies them with `CompanionInboxApplier.processImports` and `processTravelImports`, ServicesCompanionInbox.swift:73-175).
 * Android's share target runs in the app's process and writes through the repository at once (PLAN §6.3), with iOS's
 * rules: items go to an open list the account can change, else the primary list; each gets the person's own emoji for
 * its name, the catalog's aisle and the remembered amount, after the list's last item, from the recipe named; on a
 * shared list they're sent after the pause with nothing in the feed, as iOS's save observer sends what its queue adds. A
 * booking becomes a trip and its packing list. Use from the main thread.
 */
public class ShareImports(
    private val store: ListStore,
    private val repository: ListRepository,
    private val cards: HomeCardsStore,
    private val auth: AuthClient,
    private val settings: AppSettings,
    private val emoji: RememberedEmoji,
    private val history: PurchaseHistoryStore,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** The account's open lists in Home's order. */
    private suspend fun openLists(scope: String): List<ClearList> = ListDetail.inHomeOrder(store.activeLists(scope).first())

    /** The primary writable list (iOS `CompanionInboxApplier.primaryWritableList`). */
    private fun primary(lists: List<ClearList>): ClearList? =
        RecipeImport.primaryWritableList(lists, settings[AppSetting.NATIVE_GROCERY_LIST_ID])

    /**
     * The lists the share sheet offers (iOS `syncListsToAppGroup`'s summaries: the account's open lists it can change,
     * in Home's order), and the grocery list (the primary writable list when it's a grocery list).
     */
    public suspend fun destinations(): ShareDestinations {
        val scope = auth.accountScope
        val lists = openLists(scope)
        val grocery =
            primary(lists)
                ?.takeIf { it.listType == ListType.GROCERY }
                ?.id
                ?.toString()
                .orEmpty()
        return ShareDestinations(
            lists.filter { !it.isSharedViewer }.map { ShareList(it.id.toString(), it.name, scope, it.isProject) },
            grocery,
        )
    }

    /** Adds [names] to the list [listId] the sheet offered for [accountScope], from [recipe] when it names one. */
    public suspend fun addItems(
        listId: String,
        accountScope: String,
        names: List<String>,
        recipe: String?,
    ): ShareResult {
        if (accountScope != auth.accountScope) return ShareResult.AccountChanged
        val lists = openLists(accountScope)
        val id = Ids.parse(listId)
        val chosen = lists.firstOrNull { it.id == id && !it.isSharedViewer }
        val destination = chosen ?: primary(lists) ?: return ShareResult.NoList
        val remembered = emoji.remembered()
        val smart = settings[AppSetting.SMART_SUGGESTIONS]
        val amounts = names.associateWith { history.records(it) }
        val now = clock()
        // Sent like any edit, with no feed entry: iOS inserts them and only its save observer sends them.
        val added =
            repository.addItems(destination, announce = false) { current, items ->
                val made = mutableListOf<ListItem>()
                for (name in names) {
                    val item =
                        ListAdd.newItem(name, current, items + made, remembered, amounts.getValue(name), smart, now = now) ?: continue
                    made += item.copy(recipeSource = recipe)
                }
                made
            }
        if (added.isEmpty()) return ShareResult.NoList
        return if (chosen != null) ShareResult.Added(destination, added) else ShareResult.Redirected(destination, added)
    }

    /**
     * "Create Packing List" (iOS `CompanionInboxApplier.processTravelImports`): the booking kept as a trip from the share sheet, its
     * packing list made with the person's own emoji for its items, and the trip marked as made into it.
     */
    public suspend fun createPackingList(travel: TravelImport): ClearList {
        val now = clock()
        val trip =
            DetectedTrip(
                destination = travel.destination,
                startDate = travel.startDate,
                endDate = travel.endDate,
                tripTypeRaw = travel.tripTypeRaw,
                weatherCategoryRaw = travel.weatherCategoryRaw,
                source = "shareSheet",
                detectedAt = now,
                rawText = travel.rawText,
            )
        cards.saveTrip(trip)
        val remembered = emoji.remembered()
        val (list, items) = PackingListGenerator.generate(trip, zone(), now) { name -> EmojiMemory.customEmoji(name, remembered) }
        val created = repository.createList(list, items)
        cards.markTripConverted(trip.id, created.id)
        return created
    }
}
