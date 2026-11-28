package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.featureslogic.ToggleRequest
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import java.time.Instant

/**
 * A tap on a row of the shopping notification (iOS `ToggleItemIntent`, AppIntentsToggleItemIntent.swift, whose queued
 * toggle `CompanionInboxApplier.processToggles` applies, ServicesCompanionInbox.swift:115-143): the item on list [listId] is ticked or
 * unticked as the tap asks, for the account the notice was shown for only, never a view-only copy's; a grocery list's
 * purchase history follows, as for a tick in the app; and the notice shows it at once when no shopping screen runs
 * to redraw it ([ShoppingActivityService.reflectTap]). Android has no App Group inbox: the tap is applied in the app's
 * own process straight away, as iOS applies its queue as soon as the app runs. Use from the main thread.
 */
public class CompanionToggles(
    private val store: ListStore,
    private val repository: ListRepository,
    private val recorder: PurchaseHistoryRecorder,
    private val auth: AuthClient,
    private val activities: ShoppingActivityService,
    private val clock: () -> Instant = Instant::now,
) {
    /** Applies the tap; the item as it is now, or null when nothing changed (another account's tap, a view-only list, gone). */
    public suspend fun toggle(
        listId: String,
        itemId: String,
        targetChecked: Boolean,
        accountScope: String,
    ): ListItem? =
        toggle(ToggleRequest(listId = listId, itemId = itemId, targetChecked = targetChecked, requestedAt = clock()), accountScope)

    /**
     * Applies a queued tick as [request] asks: at its own time and, from a watch, in that watch's order (its source and
     * sequence; iOS `ExtensionItemMutation.apply` takes a tick only if it's newer than the last from that watch, so a
     * replay or a late delivery never ticks twice or undoes a newer one). The item as it is now, or null when nothing
     * changed (another account's tick, a view-only list, gone, or not newer).
     */
    public suspend fun toggle(
        request: ToggleRequest,
        accountScope: String,
    ): ListItem? {
        // iOS queues a tap only for the account the notice was made for, and applies it only while that account is current.
        if (accountScope != auth.accountScope) return null
        val id = Ids.parse(request.listId) ?: return null
        val list = store.copies(id).firstOrNull { it.isVisible(accountScope) } ?: return null
        val (before, after) = repository.applyCompanionToggle(list, request) ?: return null
        if (before.isChecked != after.isChecked && list.listType == ListType.GROCERY) recorder.toggled(list, after)
        activities.reflectTap(request.listId, request.itemId, request.targetChecked)
        return after
    }
}
