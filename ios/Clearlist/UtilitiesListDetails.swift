//
//  UtilitiesListDetails.swift
//  Clearlist
//
//  A list's rows by the details its items hold (ClearList V2 A12): up to two shown on each row, and sorting and filtering
//  by a detail, the status or the date. It only changes what is seen, and is kept on this device.
//

import Foundation

/// What the person chose to see on one list.
struct ListDetailChoice: Codable, Equatable {
    static let status = "status", date = "date"
    static let fieldPrefix = "field:"

    /// Names of the details on each row.
    var rows: [String] = []
    /// "status", "date" or "field:<name>"; nil is the list's own order.
    var sort: String?
    var descending = false

    var isDefault: Bool { self == ListDetailChoice() }

    static func key(_ listID: UUID) -> String { "clearlist.listDetails.\(listID.uuidString)" }

    static func load(_ listID: UUID, from defaults: UserDefaults = .standard) -> ListDetailChoice {
        guard let data = defaults.data(forKey: key(listID)),
              let choice = try? JSONDecoder().decode(ListDetailChoice.self, from: data) else { return ListDetailChoice() }
        return choice
    }

    func save(_ listID: UUID, to defaults: UserDefaults = .standard) {
        if isDefault {
            defaults.removeObject(forKey: Self.key(listID))
        } else if let data = try? JSONEncoder().encode(self) {
            defaults.set(data, forKey: Self.key(listID))
        }
    }

    /// Chooses or drops a name for the rows; a third takes the oldest one's place.
    mutating func toggleRow(_ name: String) {
        if let index = rows.firstIndex(where: { ItemFacts.plain($0) == ItemFacts.plain(name) }) {
            rows.remove(at: index)
        } else {
            rows.append(name)
            if rows.count > ItemDetailsLayout.maxRowDetails { rows.removeFirst() }
        }
    }
}

/// Show only the items whose `by` (as in `ListDetailChoice.sort`) is `key`.
struct ListDetailFilter: Equatable {
    var by: String
    var key: String
}

enum ListDetails {

    /// An item's details as they are compared: its price counts as a detail, though the app keeps it elsewhere.
    static func compared(_ item: ListItem) -> ItemFacts {
        var facts = item.details
        for builtIn in item.detailBuiltIns where builtIn.slot == .price {
            guard let value = builtIn.value, !facts.fields.contains(where: { ItemFacts.plain($0.label) == ItemFacts.plain(builtIn.label) })
            else { continue }
            facts.fields.append(.init(id: "builtin-price", label: builtIn.label, kind: value.kind, value: value, basis: .you))
        }
        return facts
    }

    /// Whether the list has anything to choose from: an item with details of its own.
    static func offered(_ items: [ListItem]) -> Bool { items.contains { $0.factsJSON?.isEmpty == false } }

    /// The names the items use, the most common first.
    static func names(_ items: [ListItem]) -> [String] {
        ItemDetailsLayout.suggestedLabels(for: ItemFacts(), in: items.map(compared), missing: []).map(\.label)
    }

    /// The chosen details of one item in one line; nil when it has none of them.
    static func rowLine(_ item: ListItem, _ chosen: [String]) -> String? {
        guard !chosen.isEmpty else { return nil }
        let facts = compared(item)
        let shown = ItemDetailsLayout.rowDetails([facts], chosen).first ?? []
        let parts = shown.compactMap { $0 }.compactMap { shown in
            facts.fields.first { $0.id == shown.id }.map { "\($0.label): \(ItemDetailText.value($0))" }
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    // MARK: - Filtering

    /// The value an item is filtered by, and the words for it.
    static func value(_ item: ListItem, by: String, today: Int = ItemDetailText.today()) -> (key: String, words: String)? {
        switch by {
        case ListDetailChoice.status:
            let status = item.details.status?.value ?? .saved
            return (status.rawValue, ItemDetailText.status(status))
        case ListDetailChoice.date:
            let days = item.details.dates.filter { $0.role != .unknown && $0.role != nil }.compactMap(\.when.days)
            if days.isEmpty { return ("none", String(localized: "No date")) }
            return days.contains { $0.upperBound >= today }
                ? ("coming", String(localized: "Coming up")) : ("passed", String(localized: "Passed"))
        default:
            let name = ItemFacts.plain(String(by.dropFirst(ListDetailChoice.fieldPrefix.count)))
            guard let field = compared(item).fields.first(where: { ItemFacts.plain($0.label) == name }),
                  let key = ItemFacts.sortKey(field) else { return nil }
            return (key, ItemDetailText.value(field))
        }
    }

    /// Every value of one detail among the items, in order.
    static func values(_ items: [ListItem], by: String) -> [(key: String, words: String)] {
        var seen: [String: String] = [:]
        for item in items {
            guard let value = value(item, by: by), seen[value.key] == nil else { continue }
            seen[value.key] = value.words
        }
        return seen.sorted { $0.key.utf8.lexicographicallyPrecedes($1.key.utf8) }.map { ($0.key, $0.value) }
    }

    static func filtered(_ items: [ListItem], _ filter: ListDetailFilter?) -> [ListItem] {
        guard let filter else { return items }
        return items.filter { value($0, by: filter.by)?.key == filter.key }
    }

    // MARK: - Sorting

    struct Run: Identifiable {
        var id: Int
        var title: String
        var items: [ListItem]
    }

    /// The items by one detail: different units or currencies each in their own run, and those without it last.
    static func runs(_ items: [ListItem], sort: String, descending: Bool) -> [Run] {
        switch sort {
        case ListDetailChoice.status:
            let order = ItemFacts.Status.allCases
            let groups = (descending ? order.reversed() : order).compactMap { status in
                let some = items.filter { ($0.details.status?.value ?? .saved) == status }
                return some.isEmpty ? nil : (ItemDetailText.status(status), some)
            }
            return groups.enumerated().map { Run(id: $0.offset, title: $0.element.0, items: $0.element.1) }
        case ListDetailChoice.date:
            let keyed = items.map { ($0, $0.details.sortKey(by: .date)) }
            let dated = keyed.compactMap { item, key in key.map { (item, $0) } }
                .enumerated().sorted { a, b in
                    a.element.1 == b.element.1 ? a.offset < b.offset
                        : a.element.1.utf8.lexicographicallyPrecedes(b.element.1.utf8) != descending
                }.map(\.element.0)
            let without = keyed.filter { $0.1 == nil }.map(\.0)
            var out: [Run] = []
            if !dated.isEmpty { out.append(Run(id: 0, title: String(localized: "By date"), items: dated)) }
            if !without.isEmpty { out.append(Run(id: 1, title: String(localized: "No date"), items: without)) }
            return out
        default:
            let name = String(sort.dropFirst(ListDetailChoice.fieldPrefix.count))
            let order = ItemDetailsLayout.order(items.map(compared), by: name, descending: descending)
            return order.enumerated().map { index, run in
                let title: String
                if run.kind == nil {
                    title = String(localized: "Without \(name)")
                } else {
                    title = [name, run.unit, run.per.map { "/ \($0)" }].compactMap { $0 }.joined(separator: " ")
                }
                return Run(id: index, title: title, items: run.items.map { items[$0] })
            }
        }
    }
}
