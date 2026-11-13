package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillText
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.billToPick
import com.mwbm.clearlist.core.model.ClearList
import java.util.UUID

/**
 * Bills on trips and stops (seams review S1; the entry points of M7 design §5.2 on the trip screens; iOS `TripBills`,
 * UtilitiesTripBills.swift): which lists a node's bill entry points cover, the More menu's bill items, the pick banner's bill,
 * the bills list's sections, and where a bill alert goes. Pure over lists, so tests pass them.
 *
 * Each trip screen (the trip's root or a stop) offers what a list's screen does, for its node: "Scan Bill" puts the bill on that
 * node; "Bills (n)" lists the bills of the node and everything below it, grouped by list when there's more than one (so the trip's
 * root lists the whole trip's, stop by stop).
 */
public object TripBills {
    /**
     * The lists a node's bill entry points cover: the node, then everything below it (breadth first, in [TripTree.children]
     * order). A leaf stop's are its own; the trip's root covers the whole trip.
     */
    public fun scope(
        node: ClearList,
        lists: List<ClearList>,
    ): List<ClearList> = listOf(node) + TripTree.descendants(node.id, lists)

    /**
     * "Scan Bill", onto the node itself: anyone who edits the trip; on a shared trip, once the server has bills and the user may
     * start one there ([com.mwbm.clearlist.core.data.SharedBills.canCreate]: owners and editors).
     */
    public fun showsScan(
        node: ClearList,
        access: TripAccess,
        readOnly: Boolean,
        sharedCanCreate: Boolean,
    ): Boolean {
        if (readOnly || !access.canEdit || node.isTemplate) return false
        return if (node.isSharedRemotely) sharedCanCreate else true
    }

    /**
     * "Bills (n)": the scope's bills, each list's from its store ([bills]: a shared trip's are the server's, a personal trip's this
     * device's), as on a list's screen.
     */
    public fun count(
        scope: List<ClearList>,
        bills: (UUID) -> List<BillSnapshot>,
    ): Int = scope.map { it.id }.distinct().sumOf { bills(it).size }

    /** One list's bills in the bills list. */
    public data class Section(
        val list: ClearList,
        val bills: List<BillSnapshot>,
    )

    /** The bills list's sections: each list of the scope that has bills, in the scope's order, with its bills (newest first). */
    public fun sections(
        scope: List<ClearList>,
        bills: (UUID) -> List<BillSnapshot>,
    ): List<Section> {
        val seen = HashSet<UUID>()
        return scope.mapNotNull { list ->
            if (!seen.add(list.id)) return@mapNotNull null
            bills(list.id).takeIf { it.isNotEmpty() }?.let { Section(list, it) }
        }
    }

    /**
     * The pick banner's bill on a shared trip's screen: as on a list's ([BillText.billToPick]: the newest open bill the user is on
     * and has picked nothing of), over the node's scope.
     */
    public fun billToPick(
        scope: List<ClearList>,
        bills: (UUID) -> List<BillSnapshot>,
        myUserId: String?,
        dismissed: Set<UUID>,
    ): BillSnapshot? = BillText.billToPick(scope.flatMap { bills(it.id) }, myUserId, dismissed)

    /** What a trip screen on top does with the bill a notification asked to open (`clearlist.openBillID`). */
    public sealed interface AlertRoute {
        /** The bill is on this screen's list: its claim screen opens here. */
        public data object Open : AlertRoute

        /** The bill is on another list of the trip: that list's screen is pushed, and it opens the bill. */
        public data class Push(
            val listId: UUID,
        ) : AlertRoute

        /** Not this trip's (another list's screen opens it, or it expires). */
        public data object Ignore : AlertRoute
    }

    public fun alertRoute(
        billListId: UUID?,
        node: ClearList,
        lists: List<ClearList>,
    ): AlertRoute {
        billListId ?: return AlertRoute.Ignore
        if (billListId == node.id) return AlertRoute.Open
        return if (TripTree.tree(node.treeRootId, lists).any { it.id == billListId }) AlertRoute.Push(billListId) else AlertRoute.Ignore
    }
}
