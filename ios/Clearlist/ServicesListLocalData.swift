//
//  ServicesListLocalData.swift
//  Clearlist
//
//  What this phone keeps under a list's id or its items' ids outside the store: how the list shows details, the purpose
//  that was suggested for it, and date reminders. It stays with the list, at sign-out too, and goes when the list goes or
//  its account is deleted. Forgotten here, whatever removed the list (Android: `ListLocalData.kt`).
//

import Foundation
import SwiftData

@MainActor
enum ListLocalData {
    private static let listPrefixes = ["clearlist.listDetails.", "clearlist.purpose.suggested.", "clearlist.dateReminders.list."]
    private static let itemPrefixes = ["clearlist.dateReminders.item.", "clearlist.dateReminders.hold."]

    /// The ids something is held for.
    private static func held(_ defaults: UserDefaults) -> (lists: [UUID], items: [UUID]) {
        let keys = defaults.dictionaryRepresentation().keys, store = DateReminderStore(defaults: defaults)
        func ids(_ prefixes: [String]) -> [UUID] {
            keys.compactMap { key in prefixes.first(where: key.hasPrefix).flatMap { UUID(uuidString: String(key.dropFirst($0.count))) } }
        }
        let items = ids(itemPrefixes) + store.since.keys.compactMap { UUID(uuidString: $0) }
            + store.ledger.keys.compactMap { UUID(uuidString: String($0.prefix { $0 != "." })) }
        return (ids(listPrefixes), Array(Set(items)))
    }

    /// Forgets all that is held for the lists and items `goes` says are gone.
    private static func forget(lists listGoes: (UUID) -> Bool, items itemGoes: (UUID) -> Bool, defaults: UserDefaults) {
        for key in defaults.dictionaryRepresentation().keys {
            func id(_ prefixes: [String]) -> UUID? {
                prefixes.first(where: key.hasPrefix).flatMap { UUID(uuidString: String(key.dropFirst($0.count))) }
            }
            if id(listPrefixes).map(listGoes) == true || id(itemPrefixes).map(itemGoes) == true {
                defaults.removeObject(forKey: key)
            }
        }
        let store = DateReminderStore(defaults: defaults)
        let since = store.since.filter { UUID(uuidString: $0.key).map(itemGoes) != true }
        if since != store.since { store.since = since }
        // A reminder's id starts with its item's (`ItemDates.prefix`).
        let ledger = store.ledger.filter { UUID(uuidString: String($0.key.prefix { $0 != "." })).map(itemGoes) != true }
        if ledger != store.ledger { store.ledger = ledger }
    }

    static func forget(lists: Set<UUID>, items: Set<UUID>, defaults: UserDefaults = .standard) {
        forget(lists: lists.contains, items: items.contains, defaults: defaults)
    }

    /// Forgets what no list or item in the store answers to any more: deleted here, on another device or by the server.
    /// An item's choices last while any row shows it. An empty store is one that hasn't loaded, so nothing is forgotten.
    /// It runs after every edit, so only the lists and items something is held for are read.
    static func sweep(in context: ModelContext, defaults: UserDefaults = .standard) {
        let (heldLists, heldItems) = held(defaults)
        guard !heldLists.isEmpty || !heldItems.isEmpty,
              let count = try? context.fetchCount(FetchDescriptor<ClearList>()), count > 0,
              let lists = try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { heldLists.contains($0.id) })),
              let items = try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { item in
                  if heldItems.contains(item.id) { true } else if let same = item.sameItemID { heldItems.contains(same) } else { false }
              })) else { return }
        let liveLists = Set(lists.map(\.id))
        let liveItems = Set(items.map(\.id)).union(items.compactMap(\.sameItemID))
        forget(lists: { !liveLists.contains($0) }, items: { !liveItems.contains($0) }, defaults: defaults)
    }
}
