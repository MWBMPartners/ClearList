//
//  ServicesInboxItemActions.swift
//  Clearlist
//
//  The two Smart Inbox actions for a thing of any kind (ClearList V2 A12; API_CONTRACT §19.5 to §19.7): `item.save` keeps
//  it as an ordinary item, `item.set_details` adds what a capture found to an item that exists, only the parts the person
//  accepted. Both are filed by `inbox_choose` alone. The kept list for what fits nowhere is here too.
//  Android: `core/data`, the same cases on supabase/tests/inbox-item-action-vectors.json.
//

import Foundation
import SwiftData

nonisolated struct InboxItemSave: Equatable, Sendable {
    var itemID: UUID
    var title: String?
    var note: String?
    var facts: InboxJSON
}

nonisolated struct InboxDetailPart: Equatable, Sendable {
    /// fields, dates, places, links, type, look, summary or concepts.
    var part: String
    var new: InboxJSON
    var old: InboxJSON?

    static let lists = ["fields", "dates", "places", "links"]
    static let wholes = ["type", "look", "summary", "concepts"]
    var isList: Bool { Self.lists.contains(part) }

    var json: InboxJSON {
        var out: [String: InboxJSON] = ["part": .string(part), "new": new]
        if let old { out["old"] = old }
        return .object(out)
    }
}

nonisolated struct InboxSetDetails: Equatable, Sendable {
    var itemID: UUID
    var checked: Bool
    var parts: [InboxDetailPart]

    var json: InboxJSON {
        .object(["new_ids": .object([:]), "parts": .array(parts.map(\.json)),
                 "target": .object(["item": .string(itemID.uuidString.lowercased()), "checked": .bool(checked)])])
    }
}

nonisolated extension InboxPayloads {
    static func itemSave(_ payload: InboxJSON) throws -> InboxItemSave {
        try checkShape(.itemSave, payload)
        guard let id = uuid(payload["new_ids"]?["item"]), let facts = payload["facts"], facts.object != nil,
              facts["v"]?.int != nil, !hasTakenPlace(facts["places"]?.array ?? [])
        else { throw InboxPayloadError(reason: "item.save is not valid") }
        return InboxItemSave(itemID: id, title: try optionalText(payload["title"], max: 200),
                             note: try optionalText(payload["note"], max: 2000), facts: facts)
    }

    static func setDetails(_ payload: InboxJSON) throws -> InboxSetDetails {
        try checkShape(.itemSetDetails, payload)
        let bad = InboxPayloadError(reason: "item.set_details is not valid")
        guard payload["new_ids"]?.object?.isEmpty == true, let id = uuid(payload["target"]?["item"]),
              case .bool(let checked)? = payload["target"]?["checked"], let rows = payload["parts"]?.array, rows.count <= 45
        else { throw bad }
        var seen: Set<String> = []
        let parts = try rows.map { row in
            guard only(row, ["part", "new", "old"]), let part = row["part"]?.string, let new = row["new"], new != .null,
                  InboxDetailPart.lists.contains(part) || InboxDetailPart.wholes.contains(part) else { throw bad }
            let old = row["old"].flatMap { $0 == .null ? nil : $0 }
            var key = part
            if InboxDetailPart.lists.contains(part) {
                guard let entry = new["id"]?.string, old == nil || old?["id"]?.string == entry else { throw bad }
                key += ":\(entry)"
            }
            guard seen.insert(key).inserted, !(part == "places" && hasTakenPlace([new])) else { throw bad }
            return InboxDetailPart(part: part, new: new, old: old)
        }
        return InboxSetDetails(itemID: id, checked: checked, parts: parts)
    }

    private static func hasTakenPlace(_ places: [InboxJSON]) -> Bool { places.contains { $0["role"]?.string == "taken" } }
}

/// The values inside a payload, read the way an item's are.
nonisolated enum InboxFacts {
    static func text(_ json: InboxJSON?) -> String? {
        guard let json, json != .null, let data = try? JSONEncoder().encode(json) else { return nil }
        return String(decoding: data, as: UTF8.self)
    }

    static func json(_ text: String?) -> InboxJSON? {
        text.flatMap { try? JSONDecoder().decode(InboxJSON.self, from: Data($0.utf8)) }
    }

    static func read(_ json: InboxJSON?) -> ItemFacts {
        if case .facts(let facts) = ItemFacts.read(text(json)) { facts } else { ItemFacts() }
    }

    /// One part's value on its own, as details.
    static func alone(_ part: String, _ value: InboxJSON) -> ItemFacts {
        read(.object(["v": .number(1), part: InboxDetailPart.lists.contains(part) ? .array([value]) : value]))
    }

    /// One part of `facts` as the wire writes it; nil when it holds nothing there.
    static func element(_ part: String, id: String?, of facts: ItemFacts) -> InboxJSON? {
        var only = ItemFacts()
        switch part {
        case "fields": only.fields = facts.fields.filter { $0.id == id }
        case "dates": only.dates = facts.dates.filter { $0.id == id }
        case "places": only.places = facts.places.filter { $0.id == id }
        case "links": only.links = facts.links.filter { $0.id == id }
        case "type": only.type = facts.type
        case "look": only.look = facts.look
        case "summary": only.summary = facts.summary
        case "concepts": only.concepts = facts.concepts
        default: break
        }
        let whole = json(only.stored)?[part]
        return InboxDetailPart.lists.contains(part) ? whole?.array?.first : whole
    }

    /// The item's own entry a new one stands against: a field by label and kind, a date or place by role, a link by address.
    static func match(_ part: String, _ new: ItemFacts, in facts: ItemFacts) -> String? {
        switch part {
        case "fields":
            guard let field = new.fields.first else { return nil }
            return facts.fields.first { ItemFacts.plain($0.label) == ItemFacts.plain(field.label) && $0.kind == field.kind }?.id
        case "dates": return facts.dates.first { $0.role == new.dates.first?.role }?.id
        case "places": return facts.places.first { $0.role == new.places.first?.role }?.id
        case "links": return facts.links.first { $0.url == new.links.first?.url }?.id
        default: return nil
        }
    }

    /// Whether two entries say the same thing: how it is known and where it was read don't matter.
    static func same(_ part: String, _ a: InboxJSON?, _ b: InboxJSON?) -> Bool {
        guard let a, let b else { return a == nil && b == nil }
        let x = alone(part, a), y = alone(part, b)
        switch part {
        case "fields": return x.fields.first?.value == y.fields.first?.value && x.fields.first?.label == y.fields.first?.label
        case "dates": return x.dates.first?.when == y.dates.first?.when && x.dates.first?.role == y.dates.first?.role
        case "places": return x.places.first?.name == y.places.first?.name && x.places.first?.address == y.places.first?.address
            && x.places.first?.lat == y.places.first?.lat && x.places.first?.lon == y.places.first?.lon
        case "links": return x.links.first?.url == y.links.first?.url
        default: return a == b
        }
    }

    /// `facts` with `part` holding `value` (nil takes it away) where the entry `id` is.
    static func setting(_ part: String, id: String?, to value: InboxJSON?, in facts: ItemFacts) -> ItemFacts {
        var out = facts
        let new = value.map { alone(part, $0) }
        func put<T>(_ rows: inout [T], _ row: T?, _ isIt: (T) -> Bool) {
            if let index = rows.firstIndex(where: isIt) {
                if let row { rows[index] = row } else { rows.remove(at: index) }
            } else if let row {
                rows.append(row)
            }
        }
        switch part {
        case "fields": put(&out.fields, new?.fields.first) { $0.id == id }
        case "dates": put(&out.dates, new?.dates.first) { $0.id == id }
        case "places": put(&out.places, new?.places.first) { $0.id == id }
        case "links": put(&out.links, new?.links.first) { $0.id == id }
        case "type": out.type = new?.type
        case "look": out.look = new?.look
        case "summary": out.summary = new?.summary
        case "concepts": out.concepts = new?.concepts ?? []
        default: break
        }
        return out
    }
}

/// The list for what fits nowhere (§19.7): made once per person, under an id both their phones work out.
enum InboxKeptList {
    static func id(for account: String) -> UUID { NamedID.uuid("clearlist:keep:v1:\(account.lowercased())") }

    static func isKept(_ list: ClearList, account: String) -> Bool { list.id == id(for: account) }

    /// The kept list of whoever it belongs to here: it is private, so it is never shared, grouped or offered as a place
    /// to put something.
    @MainActor static func isKeptPrivate(_ list: ClearList) -> Bool {
        [list.backupAccountScope, SupabaseManager.shared.currentUserId, SupabaseManager.shared.accountScope]
            .contains { $0.map { isKept(list, account: $0) } ?? false }
    }

    @MainActor static func find(or context: ModelContext, account: String) -> ClearList {
        let kept = id(for: account)
        if let list = (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == kept })))?.first,
           !list.isDeleted {
            return list
        }
        let list = ClearList(name: String(localized: "Kept for later"), emoji: "📌", listType: .general)   // OWNER REVIEW
        list.id = kept
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        return list
    }
}

/// What this device changed on an item for an accepted `item.set_details`, so Undo here puts back exactly that.
struct InboxDetailJournal {
    nonisolated struct Entry: Codable, Equatable, Sendable {
        var before: Values
        var after: Values
    }

    nonisolated struct Values: Codable, Equatable, Sendable {
        var facts: String?
        var estimatedPrice: Double?
        var costMinor: Int?
        var currency: String?
        var link: String?
        var dueDate: Date?
        var notes: String?
        var placeName: String?

        @MainActor init(_ item: ListItem) {
            let s = ItemDetailSnapshot(item)
            (facts, estimatedPrice, costMinor, currency) = (s.facts, s.estimatedPrice, s.costMinor, s.currency)
            (link, dueDate, notes, placeName) = (s.link, s.dueDate, s.notes, s.placeName)
        }
    }

    var defaults: UserDefaults
    var scope: String

    private var key: String { "clearlist.inbox.detailUndo.\(scope)" }
    private func load() -> [String: Entry] {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode([String: Entry].self, from: $0) } ?? [:]
    }
    private func save(_ all: [String: Entry]) {
        if all.isEmpty { defaults.removeObject(forKey: key) }
        else if let data = try? JSONEncoder().encode(all) { defaults.set(data, forKey: key) }
    }

    static func removeAll(scope: String, defaults: UserDefaults) {
        let journal = InboxDetailJournal(defaults: defaults, scope: scope)
        defaults.removeObject(forKey: journal.key)
        defaults.removeObject(forKey: journal.seenKey)
    }

    func entry(for action: UUID) -> Entry? { load()[action.uuidString.lowercased()] }

    func set(_ entry: Entry?, for action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = entry
        save(all)
    }

    private var seenKey: String { "clearlist.inbox.detailSeen.\(scope)" }

    /// The item's own values the person saw beside what would replace them, by place (`Slot`), when they chose it.
    func seen(for action: UUID) -> [String: String] {
        (defaults.dictionary(forKey: seenKey)?[action.uuidString.lowercased()] as? [String: String]) ?? [:]
    }

    func setSeen(_ values: [String: String]?, for action: UUID) {
        var all = defaults.dictionary(forKey: seenKey) ?? [:]
        all[action.uuidString.lowercased()] = values
        defaults.set(all, forKey: seenKey)
    }

    /// Puts back each value the accept changed, where it still stands.
    @MainActor static func restore(_ entry: Entry, on item: ListItem) {
        let now = Values(item)
        func back<V: Equatable>(_ key: ReferenceWritableKeyPath<ListItem, V>, _ path: KeyPath<Values, V>) {
            guard entry.before[keyPath: path] != entry.after[keyPath: path], now[keyPath: path] == entry.after[keyPath: path] else { return }
            item[keyPath: key] = entry.before[keyPath: path]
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

// MARK: - The applier's half

extension InboxApplier {
    /// One new item on the chosen list, under the id the server allocated. A list others see gets only the parts a
    /// preview shows. `taken` is where the photo was taken: added on this phone, and never sent.
    func writeSavedItem(_ payload: InboxItemSave, to target: ClearList, in context: ModelContext,
                        taken: PlaceMatch.Fix? = nil) throws -> Written {
        var written = Written()
        let id = payload.itemID
        if ((try? context.fetchCount(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id }))) ?? 0) > 0 {
            written.duplicates = 1
            return written
        }
        guard let title = payload.title?.trimmingCharacters(in: .whitespacesAndNewlines), !title.isEmpty
        else { throw InboxChoiceRefusal(reason: "failed") }
        let item = ListItem(id: id, name: ServerBounds.text(title, limit: ServerBounds.nameLength), emoji: "", quantity: 1,
                            unit: "each", category: .other, sortOrder: target.nextSortOrder)
        item.notes = payload.note
        context.insert(item)
        target.items.append(item)
        if case .facts(var facts) = ItemFacts.read(InboxFacts.text(payload.facts)) {
            facts.source = nil
            if target.isSharedRemotely { facts = facts.sharedCopy(keep: Set(facts.shareableParts)) }
            // A price goes to the item's own place for it, so there is one copy.
            for field in facts.fields {
                let home = ItemDetailsLayout.place(field, item.detailBuiltIns)
                guard home.slot == .price, home.has == "nothing", let value = field.value, item.setBuiltIn(.price, value)
                else { continue }
                facts = facts.remove("fields:\(field.id)")
            }
            item.setDetails(facts)
        } else if var object = payload.facts.object {
            // Written by a newer version: kept as it is, never read into.
            object["source"] = nil
            item.factsJSON = InboxFacts.text(.object(object))
        }
        if let taken, item.detailReading != .newer {
            item.setDetails(CapturePlace.adding(taken, to: item.details))
        }
        target.markAsUpdated()
        written.created = 1
        written.fingerprints[id.uuidString.lowercased()] = InboxFingerprint.savedItem(item)
        return written
    }

    /// The item an accepted `item.set_details` is for, if this person can still change it.
    func detailTarget(_ id: UUID, in context: ModelContext) throws -> ListItem {
        guard let item = (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id })))?.first,
              !item.isDeleted, let list = item.list else { throw InboxChoiceRefusal(reason: "gone") }
        guard !list.isSharedViewer, canAdd(list) else { throw InboxChoiceRefusal(reason: "view_only") }
        return item
    }

    /// Writes the accepted parts, each only where the item still holds what the person saw.
    func writeDetails(_ payload: InboxSetDetails, actionID: UUID, scope: String, in context: ModelContext) throws -> Written {
        let item = try detailTarget(payload.itemID, in: context)
        guard item.detailReading != .newer else { throw InboxChoiceRefusal(reason: "failed") }
        let before = InboxDetailJournal.Values(item)
        let journal = InboxDetailJournal(defaults: defaults, scope: scope)
        var written = Written()
        for part in payload.parts {
            let entry = part.new["id"]?.string
            let facts = item.details
            let held = InboxFacts.element(part.part, id: entry, of: facts)
            // Looked at again just before writing: what somebody changed meanwhile is left, and said.
            guard InboxFacts.same(part.part, held, part.old) else {
                if !InboxFacts.same(part.part, held, part.new) { written.duplicates += 1 }
                continue
            }
            let changed = InboxFacts.setting(part.part, id: entry, to: part.new, in: facts)
            // A detail the app has a place for goes there: an empty one, or one whose value the person saw and chose
            // to replace on this phone. Otherwise it stays a detail beside the item's own.
            if part.part == "fields" || part.part == "links", let slot = builtInSlot(part, item),
               mayFill(slot.0, item, seen: journal.seen(for: actionID)), item.setBuiltIn(slot.0, slot.1) {
                _ = item.setDetails(InboxFacts.setting(part.part, id: entry, to: nil, in: facts))
            } else if item.setDetails(changed) == false {
                throw InboxChoiceRefusal(reason: "failed")
            }
            written.created = 1
        }
        journal.set(.init(before: before, after: .init(item)), for: actionID)
        journal.setSeen(nil, for: actionID)
        item.list?.markAsUpdated()
        return written
    }

    private func mayFill(_ slot: ItemDetailsLayout.Slot, _ item: ListItem, seen: [String: String]) -> Bool {
        guard let value = item.detailBuiltIns.first(where: { $0.slot == slot })?.value else { return true }
        return seen[slot.rawValue] == ItemDetailText.value(value)
    }

    private func builtInSlot(_ part: InboxDetailPart, _ item: ListItem) -> (ItemDetailsLayout.Slot, ItemFacts.Value)? {
        let alone = InboxFacts.alone(part.part, part.new)
        if let field = alone.fields.first, let value = field.value, let slot = ItemDetailsLayout.place(field, item.detailBuiltIns).slot {
            return (slot, value)
        }
        if let link = alone.links.first, link.from != .code, item.link?.isEmpty != false { return (.link, .link(link.url)) }
        return nil
    }

    /// Undo of accepted details (§19.6): this device's own record when it made the change, else the payload's `old`.
    func takeBackDetails(_ row: InboxActionRow, scope: String, in context: ModelContext) -> Bool {
        guard let payload = try? InboxPayloads.setDetails(row.apply?["payload"] ?? row.payload) else { return false }
        let id = payload.itemID
        guard let item = (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id })))?.first,
              item.detailReading != .newer else { return false }
        let journal = InboxDetailJournal(defaults: defaults, scope: scope)
        if let entry = journal.entry(for: row.id) { InboxDetailJournal.restore(entry, on: item) }
        var facts = item.details
        for part in payload.parts {
            let entry = part.new["id"]?.string
            guard InboxFacts.same(part.part, InboxFacts.element(part.part, id: entry, of: facts), part.new) else { continue }
            facts = InboxFacts.setting(part.part, id: entry, to: part.old, in: facts)
        }
        item.setDetails(facts)
        journal.set(nil, for: row.id)
        item.list?.markAsUpdated()
        return true
    }
}
