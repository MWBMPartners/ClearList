//
//  UtilitiesTripBills.swift
//  Clearlist
//
//  Bills on trips and stops (seams review S1; the entry points of M7 design §5.2 on the trip screens): which
//  lists a node's bill entry points cover, the More menu's bill items, the pick banner's bill, the bills list's
//  sections, and where a bill alert goes. Pure over arrays, so tests pass them. Android: `feature/trip`.
//
//  Each trip screen (the trip's root or a stop) offers what a list's screen does, for its node: "Scan Bill" puts
//  the bill on that node; "Bills (n)" lists the bills of the node and everything below it, grouped by list when
//  there's more than one (so the trip's root lists the whole trip's, stop by stop).
//

import Foundation

@MainActor
enum TripBills {
    /// The lists a node's bill entry points cover: the node, then everything below it (breadth first, in
    /// `TripTree.children` order). A leaf stop's are its own; the trip's root covers the whole trip.
    static func scope(of node: ClearList, in lists: [ClearList]) -> [ClearList] {
        [node] + TripTree.descendants(of: node.id, in: lists)
    }

    /// "Scan Bill", onto the node itself: anyone who edits the trip; on a shared trip, once the server has bills
    /// and the user may start one there (`SharedBills.canCreate`: owners and editors).
    static func showsScan(node: ClearList, access: TripAccess, readOnly: Bool, sharedCanCreate: Bool) -> Bool {
        guard !readOnly, access.canEdit, !node.isTemplate else { return false }
        return node.isSharedRemotely ? sharedCanCreate : true
    }

    /// "Bills (n)": the scope's bills. A shared trip's are the server's (`sharedBills`); a personal trip's are this
    /// device's (`personalListIDs`: the list of every personal bill), as on a list's screen.
    static func count(scope: [ClearList], isShared: Bool, sharedBills: (UUID) -> [BillSnapshot], personalListIDs: [UUID?]) -> Int {
        let ids = Set(scope.map(\.id))
        if isShared { return ids.reduce(0) { $0 + sharedBills($1).count } }
        return personalListIDs.filter { $0.map(ids.contains) ?? false }.count
    }

    /// One list's bills in the bills list.
    struct Section: Identifiable {
        let list: ClearList
        let bills: [BillSnapshot]
        var id: UUID { list.id }
    }

    /// The bills list's sections: each list of the scope that has bills, in the scope's order, with its bills
    /// (each list's newest first, as its store gives them).
    static func sections(scope: [ClearList], bills: (UUID) -> [BillSnapshot]) -> [Section] {
        var seen: Set<UUID> = []
        return scope.compactMap { list in
            guard seen.insert(list.id).inserted else { return nil }
            let own = bills(list.id)
            return own.isEmpty ? nil : Section(list: list, bills: own)
        }
    }

    /// The pick banner's bill on a shared trip's screen: as on a list's (`BillText.billToPick`: the newest open bill
    /// the user is on and has picked nothing of), over the node's scope.
    static func billToPick(scope: [ClearList], bills: (UUID) -> [BillSnapshot], myUserID: String?,
                           dismissed: Set<UUID>) -> BillSnapshot? {
        BillText.billToPick(in: scope.flatMap { bills($0.id) }, myUserID: myUserID, dismissed: dismissed)
    }

    /// What a trip screen on top does with the bill a notification asked to open (`clearlist.openBillID`).
    enum AlertRoute: Equatable {
        /// The bill is on this screen's list: its claim screen opens here.
        case open
        /// The bill is on another list of the trip: that list's screen is pushed, and it opens the bill.
        case push(UUID)
        /// Not this trip's (another list's screen opens it, or it expires).
        case ignore
    }

    static func alertRoute(billListID: UUID?, node: ClearList, lists: [ClearList]) -> AlertRoute {
        guard let billListID else { return .ignore }
        if billListID == node.id { return .open }
        return TripTree.tree(rootID: node.treeRootID, in: lists).contains { $0.id == billListID } ? .push(billListID) : .ignore
    }
}

/// What a trip screen says when Move Out of Trip fails (seams review S3).
enum TripMoveOut {
    static let offline = "Connect to the internet to move a stop out of a shared trip."

    static func message(for error: Error) -> String {
        if case SharedListError.stopHasBills = error { return SharedListError.stopHasBills.errorDescription ?? offline }
        return offline
    }
}
