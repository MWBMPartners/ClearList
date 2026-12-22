package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.sync.fitServerBounds
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Every change a screen makes to a trip's shape (holiday plan M5, docs/plans/designs/M5-trips.md §4.6-4.7, §8; iOS
 * `TripTreeEdits`, ModelsTrip.swift:199-433, and the engine hooks the views call after them). The decisions are
 * [TripTreeEdits]' (pure); this stores them through [SharedListStore] and tells the sync engine, as [ListRepository]
 * does for lists and items: a shared trip's new stop is uploaded ([SharedListSyncEngine.treeListAdded]), a reorder or a
 * layout change is a metadata edit ([SharedListSyncEngine.listEdited], which sends the structure group for the owner only),
 * a stop delete queues one tombstone ([SharedListSyncEngine.deleteStop]), and a stop leaves a shared trip online only
 * ([SharedListSyncEngine.moveStopOutOfSharedTrip]). Each refuses, changing nothing (null or false), what the server
 * would refuse. Use from the main thread, where the engine is confined.
 */
public class TripRepository(
    private val store: SharedListStore,
    private val engine: SharedListSyncEngine,
    private val auth: AuthClient,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** An item shown in another list moves its details there when its trip or stop goes ([ListRepository.handingOver]). */
    private val handingOver: suspend (List<ClearList>) -> suspend () -> Unit = { {} },
) {
    private val scope: String get() = auth.accountScope

    /** The trip's lists as this account sees them: the root first (when it's here), then its stops by depth (`TripTree.tree`). */
    public suspend fun tree(rootId: UUID): List<ClearList> = TripTree.tree(rootId, store.listsInTree(rootId, scope))

    /** Every list of [list]'s tree here, for [TripTree]'s queries (orphans included). */
    public suspend fun treeLists(list: ClearList): List<ClearList> = store.listsInTree(list.treeRootId, scope)

    /** "Make This a Trip" (iOS `makeTrip`, ModelsTrip.swift:205-220): the list's event dates are stored again at local noon. */
    public suspend fun makeTrip(list: ClearList): ClearList? = edit(list) { TripTreeEdits.makeTrip(it, clock(), zone()) }

    /** A trip without stops becomes a plain list again (iOS `turnBackIntoList`, :235-243). */
    public suspend fun turnBackIntoList(list: ClearList): ClearList? {
        val lists = treeLists(list)
        return edit(list) { TripTreeEdits.turnBackIntoList(it, lists, clock()) }
    }

    /**
     * "Add Stop" (iOS `addStop`, :245-271, then `SharedListSyncEngine.treeListAdded`): a new stop under [parent], filed, with
     * the root's sharing; on a shared trip it's uploaded at once (offline, the next tree pull uploads it). Null when this
     * device can't shape the tree, or the parent can't take another stop.
     */
    public suspend fun addStop(
        name: String,
        place: Place?,
        firstDay: String?,
        lastDay: String?,
        parent: ClearList,
    ): ClearList? =
        engine.localEdit {
            val lists = treeLists(parent)
            val current = TripTree.index(lists)[parent.id] ?: return@localEdit null
            val stop = TripTreeEdits.addStop(name, place, firstDay, lastDay, current, lists, clock(), zone()) ?: return@localEdit null
            val stored = if (stop.isSharedRemotely) stop.fitServerBounds() else stop
            store.saveList(stored)
            engine.treeListAdded(stored)
            stored
        }

    /**
     * "Add to Trip…" (iOS `moveIntoTrip`, :273-286, then `treeListAdded`): a top-level, personal, childless list of the same
     * account goes under [parent]; on a shared trip it joins the trip's sharing and is uploaded.
     */
    public suspend fun moveIntoTrip(
        list: ClearList,
        parent: ClearList,
    ): ClearList? =
        engine.localEdit {
            val lists = treeLists(parent) + listOfNotNull(store.list(list.id, scope))
            val current = store.list(list.id, scope) ?: return@localEdit null
            val target = TripTree.index(lists)[parent.id] ?: return@localEdit null
            val moved = TripTreeEdits.moveIntoTrip(current, target, lists, clock()) ?: return@localEdit null
            val stored = if (moved.isSharedRemotely) moved.fitServerBounds() else moved
            store.saveList(stored)
            if (stored.isSharedRemotely) engine.treeListAdded(stored) else engine.listEdited(stored)
            stored
        }

    /**
     * A leaf stop to the top level (iOS `moveOutOfTrip`, :288-299): a personal trip's at once; a shared trip's online only
     * ([SharedListSyncEngine.moveStopOutOfSharedTrip], which throws offline). Returns the list as it now is (a shared
     * stop's copy has new ids), null when refused.
     */
    public suspend fun moveOutOfTrip(stop: ClearList): ClearList? {
        val current = store.list(stop.id, scope) ?: return null
        if (current.isSharedRemotely) {
            val newId = engine.moveStopOutOfSharedTrip(current.id)
            return store.list(newId, scope)
        }
        val lists = treeLists(current)
        return edit(current) { TripTreeEdits.moveOutOfTrip(it, lists, clock()) }
    }

    /** "Move Up" / "Move Down" among a stop's siblings (iOS `move(_:up:in:)`, :314-324); false when it can't move. */
    public suspend fun move(
        stop: ClearList,
        up: Boolean,
    ): Boolean =
        engine.localEdit {
            val lists = treeLists(stop)
            val current = TripTree.index(lists)[stop.id] ?: return@localEdit false
            val moved = TripTreeEdits.move(current, up, lists, clock()) ?: return@localEdit false
            saveChanged(lists, moved)
            true
        }

    /** Writes `sortOrderInParent` = 0…n−1 over [ordered] (siblings of one parent; iOS `reorder`, :301-312). */
    public suspend fun reorder(ordered: List<ClearList>): Boolean =
        engine.localEdit {
            val lists = ordered.firstOrNull()?.let { treeLists(it) } ?: return@localEdit false
            val byId = TripTree.index(lists)
            val current = ordered.map { byId[it.id] ?: return@localEdit false }
            val reordered = TripTreeEdits.reorder(current, clock()) ?: return@localEdit false
            saveChanged(lists, reordered)
            true
        }

    /**
     * Deletes a stop with everything below it (iOS: `treeListsWillBeDeleted`, then the subtree, deepest first): a shared
     * trip's through the engine (one tombstone for the stop; the server deletes the rest); a personal one's here.
     */
    public suspend fun deleteStop(stop: ClearList) {
        val current = store.list(stop.id, scope)?.takeIf { it.isStop } ?: return
        val handOn = handingOver(TripTreeEdits.subtree(current, treeLists(current)))
        if (current.isSharedRemotely) {
            engine.deleteStop(current.id)
        } else {
            engine.localEdit { store.deleteSubtree(TripTreeEdits.subtree(current, treeLists(current)).map { it.id }, scope) }
        }
        handOn()
    }

    /**
     * Deletes a whole trip (iOS `ListDeletion.delete`, ViewsHomeView.swift:1552-1559): a personal trip takes its stops and
     * their plans with it; a shared one goes through the engine (Stop Sharing first, then the server deletes every stop).
     */
    public suspend fun deleteTrip(root: ClearList) {
        val current = store.list(root.id, scope) ?: return
        if (current.isPermanent) return
        val handOn = handingOver(TripTreeEdits.subtree(current, treeLists(current)))
        if (current.isSharedRemotely) {
            engine.deleteList(current.id)
        } else {
            engine.localEdit { store.deleteSubtree(TripTreeEdits.subtree(current, treeLists(current)).map { it.id }, scope) }
        }
        handOn()
    }

    /**
     * Moves a plan to another stop (or day) as a copy plus a delete (`list_id` never changes on the wire, §4.8; iOS
     * `movePlan`, ModelsTrip.swift:375-409): the copy is added to [to] and sent like any new item, then the original goes
     * as a single item's delete. Returns the copy, null when either list is gone or view-only.
     */
    public suspend fun movePlan(
        item: ListItem,
        from: ClearList,
        to: ClearList,
        day: String?,
    ): ListItem? =
        engine.localEdit {
            val lists = treeLists(to)
            val source = store.list(from.id, scope)?.takeIf { !it.isSharedViewer } ?: return@localEdit null
            val target = store.list(to.id, scope)?.takeIf { !it.isSharedViewer } ?: return@localEdit null
            val original = store.items(source.id, scope).firstOrNull { it.id == item.id } ?: return@localEdit null
            val sortOrder = ListDetail.nextSortOrder(store.items(target.id, scope))
            val copy =
                TripTreeEdits
                    .movePlan(original, source, target, day, lists, sortOrder, clock(), zone())
                    .let { if (target.isSharedRemotely) it.fitServerBounds() else it }
            store.saveItem(target.id, copy, target.sharedAccountScope ?: scope)
            store.updateList(target.id, scope) { it.copy(updatedAt = clock()) }
            engine.itemAdded(copy, target)
            engine.itemWillBeDeleted(original, source)
            store.deleteItem(original.id, source.sharedAccountScope ?: scope)
            copy
        }

    /**
     * Adds an accepted AI suggestion of a local trip as an ordinary plan (AI trips A1; iOS `TripPlanEdits.addAccepted`,
     * ServicesTripPlanEdits.swift; [TripAiLocalApply]): the id the server returned is set before the insert, so the same plan is
     * never added twice, and every field goes through its `ServerBounds` rule. The draft's name, day, times, place and travel mode
     * are kept; there are no notes and no attribution on a local trip. Like an imported booking, the day's order is normalised but
     * nothing is re-flowed: the person's other plans keep their days and times. Null for a blank name, a plan already on the stop,
     * or a stop that's gone or view-only. [zone] is the zone the draft's day was worked out in.
     */
    public suspend fun addAccepted(
        draft: TripAiSuggestion,
        id: UUID,
        stop: ClearList,
        zone: ZoneId,
    ): ListItem? =
        engine.localEdit {
            val target = store.list(stop.id, scope)?.takeIf { !it.isSharedViewer } ?: return@localEdit null
            val existing = store.items(target.id, scope)
            val name = SwiftText.trimmed(ServerBounds.text(SwiftText.trimmed(draft.name), ServerBounds.NAME_LENGTH))
            if (name.isEmpty() || existing.any { it.id == id }) return@localEdit null
            val times =
                ServerBounds.planTimes(
                    draft.startAt?.let(ServerBounds::epochSeconds),
                    draft.endAt?.let(ServerBounds::epochSeconds),
                    null,
                )
            val start = times.first?.let(Instant::ofEpochSecond)
            val day = ServerBounds.dayDate(draft.dayDate) ?: start?.let { ServerBounds.dayDate(TripTime.localDate(it, zone)) }
            val order =
                if (day != null) {
                    (TripPlanEdits.plans(existing).filter { it.dayDate == day }.maxOfOrNull { it.sortOrder } ?: -1) + 1
                } else {
                    ListDetail.nextSortOrder(existing)
                }
            val made =
                ListItem(
                    id = id,
                    name = name,
                    emoji = "",
                    sortOrder = order,
                    dayDate = day,
                    startAt = start,
                    endAt = times.second?.let(Instant::ofEpochSecond),
                    place = ServerBounds.place(draft.place?.value),
                    travelModeToNext = ServerBounds.travelMode(draft.travelMode),
                    createdAt = clock(),
                )
            // The day's order is normalised, never re-flowed: only sort orders can change, so no time moves.
            val all = existing + made
            val normalized = if (day != null) TripPlanEdits.normalize(all, day) else all
            val item = normalized.first { it.id == id }.let { if (target.isSharedRemotely) it.fitServerBounds() else it }
            store.saveItem(target.id, item, target.sharedAccountScope ?: scope)
            store.updateList(target.id, scope) { it.copy(updatedAt = clock()) }
            val before = existing.associateBy { it.id }
            for (plan in normalized) {
                val old = before[plan.id] ?: continue
                if (old.sortOrder != plan.sortOrder) {
                    store
                        .updateItem(
                            target.id,
                            plan.id,
                            scope,
                        ) { it.copy(sortOrder = plan.sortOrder) }
                        ?.let { engine.itemEdited(it, target) }
                }
            }
            engine.itemAdded(item, target)
            item
        }

    /** One list's edit: stored (cut to the server bounds when it's sent), then reported to the engine. */
    private suspend fun edit(
        list: ClearList,
        change: (ClearList) -> ClearList?,
    ): ClearList? =
        engine.localEdit {
            var written: ClearList? = null
            store.updateList(list.id, scope) { current ->
                val changed = change(current)?.let { if (it.isSharedRemotely && !it.isSharedViewer) it.fitServerBounds() else it }
                written = changed
                changed ?: current
            }
            written?.also { engine.listEdited(it) }
        }

    /** Stores and reports the lists of [changed] that differ from [before]. */
    private suspend fun saveChanged(
        before: List<ClearList>,
        changed: List<ClearList>,
    ) {
        val byId = TripTree.index(before)
        for (list in changed) {
            if (byId[list.id] == list) continue
            store
                .updateList(list.id, scope) { it.copy(sortOrderInParent = list.sortOrderInParent, updatedAt = list.updatedAt) }
                ?.let { engine.listEdited(it) }
        }
    }
}
