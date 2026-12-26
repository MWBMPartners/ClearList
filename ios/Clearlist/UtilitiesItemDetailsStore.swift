//
//  UtilitiesItemDetailsStore.swift
//  Clearlist
//
//  Changing an item's details on its page (ClearList V2 A12): one change, one Undo. A detail the app has a place for goes
//  there, and a value from a newer version is never written over.
//

import Foundation
import Observation

/// Everything a change to details can touch, to put back.
nonisolated struct ItemDetailSnapshot: Codable, Equatable, Sendable {
    var facts: String?
    var estimatedPrice: Double?
    var costMinor: Int?
    var currency: String?
    var link: String?
    var dueDate: Date?
    var notes: String?
    var placeName: String?

    @MainActor init(_ item: ListItem) {
        (facts, estimatedPrice, costMinor, currency) = (item.factsJSON, item.estimatedPrice, item.costMinor, item.currency)
        (link, dueDate, notes, placeName) = (item.link, item.dueDate, item.notes, item.placeName)
    }

    /// Puts back what the change altered, and only that: what has changed since stands.
    @MainActor func restore(_ item: ListItem, after: ItemDetailSnapshot) {
        restoreBuiltIns(item, after: after)
        if facts != after.facts, item.factsJSON == after.facts {
            // "" says the details were taken away, so sync removes them everywhere.
            item.factsJSON = facts ?? (after.facts == nil ? nil : "")
        }
    }

    /// `restore` without the details kept as facts.
    @MainActor func restoreBuiltIns(_ item: ListItem, after: ItemDetailSnapshot) {
        let now = ItemDetailSnapshot(item)
        func back<V: Equatable>(_ key: ReferenceWritableKeyPath<ListItem, V>, _ mine: KeyPath<ItemDetailSnapshot, V>) {
            guard self[keyPath: mine] != after[keyPath: mine], now[keyPath: mine] == after[keyPath: mine] else { return }
            item[keyPath: key] = self[keyPath: mine]
        }
        back(\.estimatedPrice, \.estimatedPrice)
        back(\.costMinor, \.costMinor)
        back(\.currency, \.currency)
        back(\.link, \.link)
        back(\.dueDate, \.dueDate)
        back(\.notes, \.notes)
        back(\.placeName, \.placeName)
    }
}

extension ListItem {
    /// A list asks for every item's details each time it is drawn, so what a text says is worked out once.
    var detailReading: ItemFacts.Reading {
        guard let text = factsJSON, !text.isEmpty else { return .none }
        if let known = Self.readings[text] { return known }
        if Self.readings.count >= 1000 { Self.readings.removeAll() }
        let reading = ItemFacts.read(text)
        Self.readings[text] = reading
        return reading
    }
    private static var readings: [String: ItemFacts.Reading] = [:]

    /// The details as they can be shown and changed; empty when there are none.
    var details: ItemFacts {
        if case .facts(let facts) = detailReading { facts } else { ItemFacts() }
    }

    /// false: another version wrote them, or they are over the limit, so nothing was written.
    @discardableResult
    func setDetails(_ facts: ItemFacts) -> Bool {
        guard detailReading != .newer else { return false }
        var without = facts
        without.source = nil
        if without.isEmpty {
            if factsJSON != nil { factsJSON = "" }
            return true
        }
        guard let text = facts.stored else { return false }
        factsJSON = text
        return true
    }

    /// A detail the person typed: added, or changed when `id` is one of the item's. One the app has an empty place for
    /// goes there, so there is one copy. The item's own value is never replaced: a different one stays a detail beside
    /// it. false: it couldn't be kept.
    func setDetail(id: String? = nil, label: String, value: ItemFacts.Value) -> Bool {
        let facts = details
        guard let changed = facts.setField(id: id, label: label, value: value),
              let field = id.flatMap({ id in changed.fields.first { $0.id == id } }) ?? changed.fields.last else { return false }
        let home = ItemDetailsLayout.place(field, detailBuiltIns)
        if let slot = home.slot, home.has == "same" || home.has == "nothing" && field.value.map({ setBuiltIn(slot, $0) }) == true {
            return setDetails(changed.remove("fields:\(field.id)"))
        }
        return setDetails(changed)
    }
}

@MainActor @Observable
final class ItemDetailsModel {
    struct Undo {
        var message: String
        var before: ItemDetailSnapshot
        var after: ItemDetailSnapshot
        var id = UUID()
    }

    var undo: Undo?
    /// Why the last change wasn't kept.
    var problem: String?
    /// The part being edited, "" for a new detail.
    var editing: String?
    /// Names the capture said it couldn't find, to suggest.
    var missing: [String] = []

    /// One change the person made. `change` returns false when it couldn't be kept.
    @discardableResult
    func change(_ item: ListItem, _ message: String, _ change: (ListItem) -> Bool) -> Bool {
        let before = ItemDetailSnapshot(item)
        guard change(item) else {
            problem = item.detailReading == .newer
                ? String(localized: "These details were written by a newer version of ClearList.")
                : String(localized: "That is too much to keep on one item, or it isn't a value this kind can hold.")
            before.restore(item, after: ItemDetailSnapshot(item))
            return false
        }
        problem = nil
        let after = ItemDetailSnapshot(item)
        if before != after { undo = Undo(message: message, before: before, after: after) }
        return true
    }

    func performUndo(_ item: ListItem) {
        undo?.before.restore(item, after: undo!.after)
        undo = nil
    }
}
