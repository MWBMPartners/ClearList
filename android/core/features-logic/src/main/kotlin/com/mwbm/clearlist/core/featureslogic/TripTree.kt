package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Pure queries over a fetched list of lists (holiday plan M5, docs/plans/designs/M5-trips.md §1.1-1.3; iOS `TripTree`,
 * ModelsTrip.swift:79-197): children, depth and roots derived from plain ids, orphans, the Archive's filter, and the
 * zone and days a node reads in. Of duplicates (one id twice) the first is used.
 */
public object TripTree {
    /** The children of [id], by (`sortOrderInParent ?: 0`, `eventDate ?: Instant.MAX`, id) (ModelsTrip.swift:82-91). */
    public fun children(
        id: UUID,
        lists: List<ClearList>,
    ): List<ClearList> =
        unique(lists.filter { it.parentListId == id && it.id != id })
            .sortedWith(compareBy<ClearList>({ it.sortOrderInParent ?: 0 }, { it.eventDate ?: Instant.MAX }, { it.id.toString() }))

    /** Every list below [id], breadth first: depth 2 before depth 3, each level in [children] order (:106-122). */
    public fun descendants(
        id: UUID,
        lists: List<ClearList>,
    ): List<ClearList> {
        val result = mutableListOf<ClearList>()
        val seen = hashSetOf(id)
        var level = listOf(id)
        while (level.isNotEmpty() && result.size < TripLayout.MAX_LISTS * 2) {
            val next = mutableListOf<UUID>()
            for (parent in level) {
                for (child in children(parent, lists)) {
                    if (!seen.add(child.id)) continue
                    result += child
                    next += child.id
                }
            }
            level = next
        }
        return result
    }

    /** 1 for a root, 2 for a stop, 3 for a sub-stop. A missing parent counts as a root above (:124-135). */
    public fun depth(
        list: ClearList,
        lists: List<ClearList>,
    ): Int {
        val byId = index(lists)
        var depth = 1
        var current = list
        while (depth < TripLayout.MAX_DEPTH) {
            val parentId = current.parentListId ?: break
            depth++
            val parent = byId[parentId]?.takeIf { it.id != current.id } ?: break
            current = parent
        }
        return depth
    }

    /** The root first (when present), then its descendants by depth (:137-140). */
    public fun tree(
        rootId: UUID,
        lists: List<ClearList>,
    ): List<ClearList> = listOfNotNull(index(lists)[rootId]) + descendants(rootId, lists)

    /** The list at the top of [list]'s tree, when it's here (:142-145). */
    public fun root(
        list: ClearList,
        lists: List<ClearList>,
    ): ClearList? = if (list.rootListId == null) list else index(lists)[list.treeRootId]

    /**
     * Lists whose root (or parent) isn't on this device: not delivered yet, or deleted by an older build (:147-155). They
     * show in the Archive as ordinary archived lists (§3.3).
     */
    public fun orphans(lists: List<ClearList>): List<ClearList> {
        val byId = index(lists)
        return unique(
            lists.filter { list ->
                val parent = list.parentListId ?: return@filter false
                byId[parent] == null || byId[list.rootListId ?: parent] == null
            },
        )
    }

    /**
     * What the Archive lists from its [archived] lists (§3.3; :157-161): the top-level ones (stops are filed there by
     * convention, never shown as such) plus every orphan, so it can be restored or deleted.
     */
    public fun archiveShown(
        archived: List<ClearList>,
        allLists: List<ClearList>,
    ): List<ClearList> = unique(archived.filter { it.parentListId == null } + orphans(allLists))

    /** Whether a stop can go under [parent]: a trip node at depth 1 or 2, whose tree has room (:163-167). */
    public fun canAddChild(
        parent: ClearList,
        lists: List<ClearList>,
    ): Boolean =
        parent.isTripNode &&
            depth(parent, lists) < TripLayout.MAX_DEPTH &&
            tree(parent.treeRootId, lists).size < TripLayout.MAX_LISTS

    /**
     * The zone a node's days and times read in (§5; :169-180): its own zone ([ownZone]) when it has one, else its parent's,
     * up to the root, else [fallback] (the device's: a trip without any place).
     */
    public fun zone(
        node: ClearList,
        lists: List<ClearList>,
        fallback: ZoneId = ZoneId.systemDefault(),
    ): ZoneId = zone(node, index(lists), fallback)

    /** [zone] over lists already indexed by [index], for a caller that reads many nodes of the same lists. */
    public fun zone(
        node: ClearList,
        byId: Map<UUID, ClearList>,
        fallback: ZoneId = ZoneId.systemDefault(),
    ): ZoneId {
        var current: ClearList? = node
        repeat(TripLayout.MAX_DEPTH) {
            val list = current ?: return fallback
            ownZone(list)?.let { return it }
            current = list.parentListId?.let(byId::get)
        }
        return fallback
    }

    /**
     * The zone of a node's own stored place, null when it has none (its zone is then inherited; :182-190). The stored
     * place, not `EventPlace.effective`: an older build that edits the place's text leaves the place fields behind, and the
     * node's noons and plan times were written in that zone, so its days and times don't shift under it.
     */
    public fun ownZone(node: ClearList): ZoneId? = zoneOf(ServerBounds.place(node.place)?.timeZoneId)

    /**
     * Whether the node has an own or inherited zone ([ownZone] up to the root); false for a trip with no place (iOS
     * `TripTree.hasZone`, UtilitiesTripZone.swift: the zone-less note's condition).
     */
    public fun hasZone(
        node: ClearList,
        lists: List<ClearList>,
    ): Boolean {
        val byId = index(lists)
        var current: ClearList? = node
        repeat(TripLayout.MAX_DEPTH) {
            val list = current ?: return false
            if (ownZone(list) != null) return true
            current = list.parentListId?.let(byId::get)
        }
        return false
    }

    /** A node's local days (§5; :192-195): its range in its zone, at most [TripTime.DAY_LIMIT]; none without a start. */
    public fun days(
        node: ClearList,
        lists: List<ClearList>,
        fallback: ZoneId = ZoneId.systemDefault(),
    ): List<String> = days(node, index(lists), fallback)

    /** [days] over lists already indexed by [index]. */
    public fun days(
        node: ClearList,
        byId: Map<UUID, ClearList>,
        fallback: ZoneId = ZoneId.systemDefault(),
    ): List<String> = TripTime.days(node.eventDate, EventRange.effectiveEnd(node) ?: node.eventDate, zone(node, byId, fallback))

    /** The trip's days: the union of every node's (a trip without stops: the root's own; :197-200). */
    public fun tripDays(
        rootId: UUID,
        lists: List<ClearList>,
        fallback: ZoneId = ZoneId.systemDefault(),
    ): List<String> = TripTime.tripDays(tree(rootId, lists).map { days(it, lists, fallback) })

    /** Lists by id, the first of duplicates (:202-204). */
    public fun index(lists: List<ClearList>): Map<UUID, ClearList> {
        val byId = LinkedHashMap<UUID, ClearList>()
        for (list in lists) byId.putIfAbsent(list.id, list)
        return byId
    }

    /** A zone id the JDK and ART both know, or null. */
    internal fun zoneOf(id: String?): ZoneId? =
        id?.let {
            try {
                ZoneId.of(it)
            } catch (_: DateTimeException) {
                null
            }
        }

    private fun unique(lists: List<ClearList>): List<ClearList> {
        val seen = HashSet<UUID>()
        return lists.filter { seen.add(it.id) }
    }
}

/**
 * The edits that shape a tree (iOS `TripTreeEdits`, ModelsTrip.swift:199-433), as pure functions over immutable lists:
 * each returns the changed lists, or null, changing nothing, for what the server would refuse: a non-owner's copy, a 4th
 * level, a 51st list, a list with stops moving, a shared list moving in. `TripRepository` (`core/data`) stores the result
 * and calls the sync engine's hooks for shared trees.
 */
public object TripTreeEdits {
    /**
     * Makes [list] a trip (an edit of `layout`, owner-only on the server; ModelsTrip.swift:205-220). Its event dates, if
     * any, become its days: each is stored again at local noon of the day it reads as, in the trip's zone (§5).
     */
    public fun makeTrip(
        list: ClearList,
        now: Instant = Instant.now(),
        fallback: ZoneId = ZoneId.systemDefault(),
    ): ClearList? {
        if (!list.canShapeTree || list.isTemplate) return null
        val zone = TripTree.zone(list, listOf(list), fallback)

        fun noon(date: Instant?): Instant? = date?.let { TripTime.noon(TripTime.localDate(it, zone), zone) }
        return list.copy(
            layout = TripLayout.ITINERARY,
            eventDate = noon(list.eventDate) ?: list.eventDate,
            eventEndDate = noon(list.eventEndDate) ?: list.eventEndDate,
            // The server refuses a trip in a folder (D46): its folder is kept on this device.
            groupId = null,
            folderId = list.groupId ?: list.folderId,
            updatedAt = now,
        )
    }

    /** A trip without live stops becomes a plain list again; its plans keep their fields (:235-243). */
    public fun turnBackIntoList(
        list: ClearList,
        lists: List<ClearList>,
        now: Instant = Instant.now(),
    ): ClearList? {
        if (!list.canShapeTree || list.parentListId != null || !list.isItinerary || TripTree.children(list.id, lists).isNotEmpty()) {
            return null
        }
        return list.copy(layout = null, updatedAt = now)
    }

    /**
     * A new stop under [parent] (ModelsTrip.swift:232-258): the name trimmed (else the place's), the place (both `eventPlace`
     * and `place`, M4 §4.1), the first and last day at local noon in the stop's zone (§5; none for a stop without dates),
     * the itinerary layout, parent and root ids, `sortOrderInParent` = max(siblings) + 1, filed, and the root's
     * `backupAccountScope` and sharing fields. Null when this device can't shape the tree or the parent can't take a stop.
     * Call `SharedListSyncEngine.treeListAdded` after saving it.
     */
    public fun addStop(
        name: String,
        place: Place?,
        firstDay: String?,
        lastDay: String?,
        parent: ClearList,
        lists: List<ClearList>,
        now: Instant = Instant.now(),
        fallback: ZoneId = ZoneId.systemDefault(),
    ): ClearList? {
        if (!parent.canShapeTree || !TripTree.canAddChild(parent, lists)) return null
        val root = TripTree.root(parent, lists) ?: parent
        val bounded = ServerBounds.place(place)
        val trimmed = NewListForm.trimmed(name)
        var stop =
            ClearList(
                name = trimmed.ifEmpty { bounded?.name ?: trimmed },
                emoji = parent.emoji,
                listType = parent.listType,
                accentColorHex = parent.accentColorHex,
                eventPlace = bounded?.name,
                place = bounded,
                createdAt = now,
                updatedAt = now,
            )
        val zone = TripTree.zoneOf(bounded?.timeZoneId) ?: TripTree.zone(parent, lists, fallback)
        val first = ServerBounds.dayDate(firstDay)
        val start = first?.let { TripTime.noon(it, zone) }
        if (first != null && start != null) {
            val last = ServerBounds.dayDate(lastDay)?.takeIf { it >= first }
            stop = stop.copy(eventDate = start, eventEndDate = last?.let { TripTime.noon(it, zone) })
        }
        return join(stop, parent, root, lists)
    }

    /**
     * Moves an existing top-level, personal, childless list into a tree of the same owner (invariants 4, 5;
     * ModelsTrip.swift:275-288). Call `SharedListSyncEngine.treeListAdded` after saving: on a shared trip it uploads it.
     */
    public fun moveIntoTrip(
        list: ClearList,
        parent: ClearList,
        lists: List<ClearList>,
        now: Instant = Instant.now(),
    ): ClearList? {
        val root = TripTree.root(parent, lists) ?: parent
        val sameAccount =
            !root.isSharedRemotely ||
                list.backupAccountScope == ClearList.UNASSIGNED_SCOPE ||
                list.backupAccountScope == root.sharedAccountScope
        if (list.id == parent.id ||
            list.id == parent.treeRootId ||
            list.parentListId != null ||
            list.isSharedRemotely ||
            list.isTemplate ||
            TripTree.children(list.id, lists).isNotEmpty() ||
            !parent.canShapeTree ||
            !TripTree.canAddChild(parent, lists) ||
            !sameAccount
        ) {
            return null
        }
        return join(list, parent, root, lists).copy(updatedAt = now)
    }

    /** A leaf goes to the top level: parent, root and order null, no longer filed (ModelsTrip.swift:290-301). */
    public fun moveOutOfTrip(
        list: ClearList,
        lists: List<ClearList>,
        now: Instant = Instant.now(),
    ): ClearList? {
        if (!list.canShapeTree || list.parentListId == null || TripTree.children(list.id, lists).isNotEmpty()) return null
        return list.copy(parentListId = null, rootListId = null, sortOrderInParent = null, updatedAt = now).unfiledFromTrip()
    }

    /**
     * `sortOrderInParent` = 0…n−1 over [ordered] (siblings of one parent), written only where it reads differently (§4.8;
     * null reads as 0; ModelsTrip.swift:303-314). Returns [ordered] as it now is, null when refused.
     */
    public fun reorder(
        ordered: List<ClearList>,
        now: Instant = Instant.now(),
    ): List<ClearList>? {
        val parent = ordered.firstOrNull()?.parentListId ?: return null
        if (!ordered.all { it.parentListId == parent && it.canShapeTree }) return null
        return ordered.mapIndexed { index, list ->
            if ((list.sortOrderInParent ?: 0) == index) list else list.copy(sortOrderInParent = index, updatedAt = now)
        }
    }

    /** "Move Up" / "Move Down" among the stop's siblings (:314-324): the siblings as they now are, null when it can't move. */
    public fun move(
        stop: ClearList,
        up: Boolean,
        lists: List<ClearList>,
        now: Instant = Instant.now(),
    ): List<ClearList>? {
        val parent = stop.parentListId ?: return null
        val siblings = TripTree.children(parent, lists).toMutableList()
        val index = siblings.indexOfFirst { it.id == stop.id }
        if (index < 0) return null
        val target = if (up) index - 1 else index + 1
        if (target !in siblings.indices) return null
        siblings[index] = siblings[target].also { siblings[target] = siblings[index] }
        return reorder(siblings, now)
    }

    /** The list and every descendant, deepest first (what a delete removes; :326-329). */
    public fun subtree(
        list: ClearList,
        lists: List<ClearList>,
    ): List<ClearList> = (listOf(list) + TripTree.descendants(list.id, lists)).reversed()

    /** [reidentify]'s result: the lists with their new ids, and old → new for lists and items. */
    public data class Reidentified(
        val lists: List<ClearList>,
        val ids: Map<UUID, UUID>,
    ) {
        /** The new id of [old], or [old] itself when it wasn't re-identified. */
        public operator fun get(old: UUID): UUID = ids[old] ?: old
    }

    /**
     * New ids for a whole tree and its items, with parent and root rewritten through the same map (Stop Sharing, §4.7: the
     * detached copies must not collide with the server's rows; ModelsTrip.swift:331-354). [itemIds] gives each list's item
     * ids; [newId] makes each new id from the old (random by default; `TripTreeSync.readoptedId` where every device must
     * reach the same ids). Ids outside the map are kept.
     */
    public fun reidentify(
        tree: List<ClearList>,
        itemIds: (UUID) -> List<UUID> = { emptyList() },
        newId: (UUID) -> UUID = { UUID.randomUUID() },
    ): Reidentified {
        val map = LinkedHashMap<UUID, UUID>()
        for (list in tree) {
            map[list.id] = newId(list.id)
            for (item in itemIds(list.id)) map[item] = newId(item)
        }
        val lists =
            tree.map { list ->
                list.copy(
                    id = map.getValue(list.id),
                    parentListId = list.parentListId?.let { map[it] ?: it },
                    rootListId = list.rootListId?.let { map[it] ?: it },
                )
            }
        return Reidentified(lists, map)
    }

    /**
     * A plan's copy for another stop (a copy plus a delete: `list_id` never changes on the wire, §4.8; ModelsTrip.swift:375-409):
     * every field (the plan groups, check, cross-out, due date, assignee, link, adder) with [day] (null = Ideas) and
     * [sortOrder], the target's next. A timed plan keeps its local time of day, read in its old stop's zone and written on
     * [day] in the new stop's (`TripTime.moveTime`; the end moves with it); one sent to Ideas keeps its times (§1.2).
     * [lists] (the trip's lists, required: without them an inherited zone would silently read as the device's) resolves
     * both zones. `TripRepository.movePlan` inserts it and deletes [item] through the engine's hooks.
     */
    public fun movePlan(
        item: ListItem,
        from: ClearList?,
        stop: ClearList,
        day: String?,
        lists: List<ClearList>,
        sortOrder: Int,
        now: Instant = Instant.now(),
        fallback: ZoneId = ZoneId.systemDefault(),
    ): ListItem {
        var copy =
            PermanentListCycle.copyOf(item, keepChecked = true, now = now).copy(
                crossedOutAt = item.crossedOutAt,
                crossedOutBy = item.crossedOutBy,
                dueDate = item.dueDate,
                addedBy = item.addedBy,
                dayDate = ServerBounds.dayDate(day),
                sortOrder = sortOrder,
            )
        val target = copy.dayDate
        val start = item.startAt
        if (target != null && start != null) {
            val zone = from?.let { TripTree.zone(it, lists, fallback) } ?: fallback
            TripTime.moveTime(start, zone, target, TripTree.zone(stop, lists, fallback))?.let { moved ->
                copy = copy.copy(startAt = moved, endAt = item.endAt?.let { moved.plusSeconds(it.epochSecond - start.epochSecond) })
            }
        }
        return copy
    }

    /** The tree fields of a list joining [parent]'s tree, filed, with the root's sharing (ModelsTrip.swift:413-422). */
    private fun join(
        list: ClearList,
        parent: ClearList,
        root: ClearList,
        lists: List<ClearList>,
    ): ClearList {
        val orders = TripTree.children(parent.id, lists).filter { it.id != list.id }.map { it.sortOrderInParent ?: 0 }
        val joined =
            list
                .copy(
                    layout = TripLayout.ITINERARY,
                    parentListId = parent.id,
                    rootListId = parent.treeRootId,
                    sortOrderInParent = ServerBounds.sortOrderInParent((orders.maxOrNull() ?: -1) + 1),
                    // A stop is in no folder (D2), and the server refuses a `group_id` on one.
                    groupId = null,
                ).filedUnderTrip()
        return inheritSharing(joined, root)
    }

    /** The root's backup scope and sharing fields (a shared tree's stops are shared copies like the root; :405-412). */
    public fun inheritSharing(
        list: ClearList,
        root: ClearList,
    ): ClearList =
        list.copy(
            backupAccountScope = root.backupAccountScope,
            isSharedRemotely = root.isSharedRemotely,
            sharedAccountScope = root.sharedAccountScope,
            shareRole = root.shareRole,
            shareOwnerId = root.shareOwnerId,
        )
}
