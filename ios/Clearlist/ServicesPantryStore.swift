//
//  ServicesPantryStore.swift
//  Clearlist
//
//  The pantry, on this device only (ClearList V2): one JSON value in UserDefaults for each account, so it needs no server
//  table and no iCloud schema change. Signing out hides an account's entries, as it does its lists; deleting the account
//  removes them. Entries made while signed out move to the account that signs in.
//

import Foundation

@MainActor
struct PantryStore {
    static let keyPrefix = "clearlist.pantry."
    private let defaults: UserDefaults
    private let scope: String

    init(scope: String? = nil, defaults: UserDefaults = .standard) {
        self.scope = (scope ?? SupabaseManager.shared.accountScope).lowercased()
        self.defaults = defaults
    }

    private var key: String { Self.keyPrefix + scope }

    private func read(_ key: String) -> [Pantry.Entry] {
        defaults.json([Pantry.Entry].self, forKey: key) ?? []
    }

    private func write(_ entries: [Pantry.Entry]) {
        if entries.isEmpty {
            defaults.removeObject(forKey: key)
        } else {
            defaults.setJSON(entries, forKey: key)
        }
    }

    func entries() -> [Pantry.Entry] {
        let guest = Self.keyPrefix + "guest"
        if scope != "guest", defaults.object(forKey: guest) != nil {
            write(read(guest).reduce(read(key)) { Pantry.saving($1, to: $0) })
            defaults.removeObject(forKey: guest)
        }
        return Pantry.sorted(read(key))
    }

    func save(_ entry: Pantry.Entry) { write(Pantry.saving(entry, to: entries())) }

    /// "Still have it" or "Used up", said today of something the app worked out.
    func say(_ name: String, gone: Bool, day: String) {
        write(Pantry.saying(name, gone: gone, day: day, id: UUID().uuidString.lowercased(), in: entries()))
    }

    func remove(_ id: String) { write(entries().filter { $0.id != id }) }

    /// Account deletion: this account's entries go; another account's stay.
    func forget() { defaults.removeObject(forKey: key) }
}
