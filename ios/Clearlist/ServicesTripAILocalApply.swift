//
//  ServicesTripAILocalApply.swift
//  Clearlist
//
//  A local trip's accepted AI suggestions become plans on this device (AI trips I1; API_CONTRACT §2.16 `accept`:
//  "on a local trip no plan is written: a fresh item id per draft, for the app to insert once"). The server never
//  holds a local trip's plans, so the app inserts each accepted draft, through `TripPlanEdits.addAccepted`, under
//  the id the server returned.
//
//  • ONCE. An applied ledger (the item ids already inserted, `UserDefaults` key
//    `clearlist.trip-ai.<account>.<trip>.applied`) stops a plan the person deleted from coming back when the state
//    still lists its draft as accepted (the server keeps accepted drafts 90 days), and stops a retried reply from
//    inserting it twice.
//  • NEVER MOVES. Plans already on the trip keep their days and times; nothing is re-flowed.
//  • ONLY ACCEPTED. A draft that is suggested, discarded or superseded never becomes a plan.
//  Android: `core/data` `TripAiLocalApply.kt` (`TripAiLocalApplyTest`).
//

import Foundation
import SwiftData

/// The ids of the plans already inserted for a local trip's accepted drafts, per account and trip.
nonisolated enum TripAILedger {
    static let prefix = "clearlist.trip-ai."

    static func key(scope: String, trip: UUID) -> String { "\(prefix)\(scope).\(TripAIStamp.lower(trip)).applied" }

    static func load(scope: String, trip: UUID, defaults: UserDefaults = .standard) -> Set<String> {
        Set(defaults.stringArray(forKey: key(scope: scope, trip: trip)) ?? [])
    }

    static func save(_ ledger: Set<String>, scope: String, trip: UUID, defaults: UserDefaults = .standard) {
        defaults.set(ledger.sorted(), forKey: key(scope: scope, trip: trip))
    }

    /// Every ledger of every account (sign-out and account switches).
    static func removeAll(in defaults: UserDefaults = .standard) {
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix(prefix) { defaults.removeObject(forKey: key) }
    }
}

@MainActor
enum TripAILocalApply {
    /// Inserts the plan of each accepted draft of a local trip's `state` that isn't in `ledger` yet, on its stop,
    /// and adds its id (lowercase) to `ledger`. Returns the plans inserted, in the state's order. A draft whose
    /// plan is already on a list of the trip is only recorded; one whose stop is gone isn't (it can't be placed).
    @discardableResult
    static func apply(_ state: TripAIState, lists: [ClearList], context: ModelContext, ledger: inout Set<String>) throws -> [ListItem] {
        guard state.mode == .local else { return [] }
        let stops = TripTree.index(lists)
        let held = Set(lists.filter { !$0.isDeleted }.flatMap { $0.items.map(\.id) })
        var added: [ListItem] = []
        for draft in state.suggestions where draft.statusValue == .accepted {
            guard let itemID = draft.acceptedItemId else { continue }
            let key = TripAIStamp.lower(itemID)
            if ledger.contains(key) { continue }
            if held.contains(itemID) {
                ledger.insert(key)
                continue
            }
            guard let stop = stops[draft.listId], stop.isTripNode,
                  stop.id == state.tripId || stop.rootListID == state.tripId else { continue }
            let zone = TimeZone(identifier: draft.zone) ?? TripTree.zone(of: stop, in: lists)
            if let item = TripPlanEdits.addAccepted(draft, id: itemID, to: stop, zone: zone, in: context) {
                added.append(item)
                ledger.insert(key)
            }
        }
        if !added.isEmpty { try context.save() }
        return added
    }

    /// `apply` with the account's ledger read from and written back to `defaults`.
    @discardableResult
    static func applyAndRecord(_ state: TripAIState, scope: String, lists: [ClearList], context: ModelContext,
                               defaults: UserDefaults = .standard) throws -> [ListItem] {
        guard scope != "guest" else { return [] }
        var ledger = TripAILedger.load(scope: scope, trip: state.tripId, defaults: defaults)
        let before = ledger
        defer { if ledger != before { TripAILedger.save(ledger, scope: scope, trip: state.tripId, defaults: defaults) } }
        return try apply(state, lists: lists, context: context, ledger: &ledger)
    }
}
