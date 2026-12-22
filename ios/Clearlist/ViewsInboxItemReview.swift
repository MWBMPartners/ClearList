//
//  ViewsInboxItemReview.swift
//  Clearlist
//
//  Reviewing a capture of any kind in the Smart Inbox (ClearList V2 A12): what it is, its details, editable before
//  saving, and where it goes (`item.save`); or what was found for an item that exists, taken line by line
//  (`item.set_details`). The reading's words are a stranger's: plain text only. Words are OWNER REVIEW.
//
//  Identifiers (`<id>` is the lower-case action id): `inbox-item-<id>`, `inbox-item-name-<id>`, `inbox-item-note-<id>`,
//  `inbox-keep-<id>`, `inbox-offer-<id>-<part>`, `inbox-accept-<id>`.
//

import SwiftData
import SwiftUI

/// What a review of `item.save` sends back, and only when the person changed something.
enum InboxItemReview {
    static func correction(_ payload: InboxItemSave, title: String, note: String, draft: ListItem) throws -> InboxJSON? {
        let title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let note = note.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty else { throw InboxEditError.empty(String(localized: "The name")) }
        guard title.unicodeScalars.count <= 200 else { throw InboxEditError.tooLong(String(localized: "The name")) }
        guard note.unicodeScalars.count <= 2000 else { throw InboxEditError.tooLong(String(localized: "The note")) }
        // As values: the same object can be written with its keys in any order.
        let detailsChanged = InboxFacts.json(draft.factsJSON) != payload.facts
        guard title != payload.title || note != (payload.note ?? "") || detailsChanged else { return nil }
        var facts = payload.facts
        if detailsChanged, draft.detailReading != .newer {
            var changed = draft.details
            changed.source = InboxFacts.read(payload.facts).source
            guard let written = InboxFacts.json(changed.stored) else { throw InboxEditError.tooLong(String(localized: "The details")) }
            facts = written
        }
        var out: [String: InboxJSON] = ["new_ids": .object(["item": .string(payload.itemID.uuidString.lowercased())]),
                                        "title": .string(title), "facts": facts]
        if !note.isEmpty { out["note"] = .string(note) }
        return .object(out)
    }

    /// A line of an `item.set_details` offer: the payload's part, what the item holds now, and what it would take.
    struct Line: Identifiable, Equatable {
        var id: String
        var label: String
        var new: String
        /// nil: the item has nothing there.
        var current: String?
        /// What the person typed, or the app's own place: never taken unless they choose it.
        var isYours: Bool
        var part: InboxDetailPart
        /// The app's own place whose value `current` is.
        var slot: ItemDetailsLayout.Slot? = nil
    }

    /// Only what would change something, each with `old` as the item holds it now.
    static func lines(_ payload: InboxSetDetails, item: ListItem) -> [Line] {
        var object: [String: InboxJSON] = ["v": .number(1)]
        for part in payload.parts {
            if part.isList { object[part.part] = .array((object[part.part]?.array ?? []) + [part.new]) }
            else { object[part.part] = part.new }
        }
        let found = InboxFacts.read(.object(object)), facts = item.details
        let builtIns = item.detailBuiltIns
        return ItemDetailsLayout.offer(found, facts, builtIns).compactMap { offer -> Line? in
            guard offer.what == "add" || offer.what == "differs" else { return nil }
            let pieces = offer.part.split(separator: ":", maxSplits: 1).map(String.init)
            guard var part = payload.parts.first(where: {
                $0.part == pieces[0] && (pieces.count == 1 || $0.new["id"]?.string == pieces[1])
            }) else { return nil }
            let alone = InboxFacts.alone(part.part, part.new)
            let (label, new) = words(part.part, alone)
            var current: String?
            if part.isList {
                let held = offer.with.map { String($0.split(separator: ":", maxSplits: 1).last ?? "") }
                    ?? InboxFacts.match(part.part, alone, in: facts)
                if let held, let element = InboxFacts.element(part.part, id: held, of: facts) {
                    // One that replaces another keeps its id.
                    part.new = setting(id: held, in: part.new)
                    part.old = element
                    current = words(part.part, InboxFacts.alone(part.part, element)).1
                } else {
                    if let id = part.new["id"]?.string, InboxFacts.element(part.part, id: id, of: facts) != nil {
                        part.new = setting(id: String(UUID().uuidString.lowercased().prefix(12)), in: part.new)
                    }
                    part.old = nil
                    if let slot = offer.slot, offer.what == "differs",
                       let value = builtIns.first(where: { $0.slot == slot })?.value {
                        current = ItemDetailText.value(value)
                    }
                }
            } else {
                part.old = InboxFacts.element(part.part, id: nil, of: facts)
                current = part.old.map { words(part.part, InboxFacts.alone(part.part, $0)).1 }
            }
            return Line(id: offer.part, label: label, new: new, current: current,
                        isYours: offer.isYours || offer.what == "differs", part: part,
                        slot: offer.what == "differs" ? offer.slot : nil)
        }
    }

    private static func setting(id: String, in json: InboxJSON) -> InboxJSON {
        var object = json.object ?? [:]
        object["id"] = .string(id)
        return .object(object)
    }

    private static func words(_ part: String, _ facts: ItemFacts) -> (String, String) {
        switch part {
        case "fields":
            return facts.fields.first.map { field in
                if case .date(let when)? = field.value { return (field.label, ItemDetailText.date(when, or: ItemFacts.other(field))) }
                return (field.label, ItemDetailText.value(field))
            } ?? ("", "")
        case "dates":
            return facts.dates.first.map { (ItemDetailText.role($0.role), ItemDetailText.date($0.when, or: ItemFacts.other($0))) }
                ?? ("", "")
        case "places": return (String(localized: "Place"), facts.places.first.map(ItemDetailText.place) ?? "")
        case "links": return (String(localized: "Link"), facts.links.first.map { ItemFacts.host($0.url) ?? $0.url } ?? "")
        case "type": return (String(localized: "What it is"), facts.type ?? "")
        case "summary": return (String(localized: "Summary"), facts.summary ?? "")
        case "concepts": return (String(localized: "Words for it"), facts.concepts.joined(separator: ", "))
        default: return (String(localized: "Look"), facts.look?.rawValue ?? "")
        }
    }
}

// MARK: - item.save

struct InboxItemSaveCard<Extra: View>: View {
    let action: InboxActionRow
    let store: InboxStore
    @Binding var working: Bool
    let finished: (InboxStore.ChoiceOutcome) -> Void
    /// Dismiss.
    @ViewBuilder let extra: Extra

    @Environment(\.openURL) private var openURL
    @State private var title = ""
    @State private var note = ""
    @State private var draft: ListItem?
    @State private var details = ItemDetailsModel()

    private var id: String { action.id.uuidString.lowercased() }
    private var payload: InboxItemSave? { try? InboxPayloads.itemSave(action.applyPayload) }

    private var understanding: InboxJSON? {
        guard let payload else { return nil }
        let subject = payload.facts["source"]?["subject"]?.int ?? 0
        let subjects = store.importRow(action.importID)?.understanding?["subjects"]?.array ?? []
        return subjects.indices.contains(subject) ? subjects[subject] : nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let payload, let draft {
                if payload.title == nil {
                    Text("Not sure what this is")
                        .appFont(size: 17, weight: .semibold)
                    Text("Give it a name and keep it, or dismiss it.")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }
                TextField("Name", text: $title, axis: .vertical)
                    .appFont(size: 17, weight: .semibold)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("inbox-item-name-\(id)")
                TextField("Note", text: $note, axis: .vertical)
                    .appFont(size: 15)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("inbox-item-note-\(id)")
                ItemDetailsBlock(item: draft, model: details, accent: Theme.current.accent, readOnly: false) { openURL($0) }
                    .modifier(ItemDetailsPresentations(item: draft, model: details))
                notes
                if let problem = details.problem {
                    Text(problem).appFont(size: 13).foregroundStyle(Color.warningText)
                }
                if store.canChoose {
                    InboxChooserView(action: action, store: store, details: store.importRow(action.importID)?.details,
                                     ruleNote: nil, working: $working,
                                     correction: { try InboxItemReview.correction(payload, title: title, note: note, draft: draft) },
                                     finished: finished) {
                        Button("Keep for Later") { keep(payload, draft) }
                            .buttonStyle(.bordered)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("inbox-keep-\(id)")
                        extra
                    }
                } else {
                    extra
                }
            } else {
                Text("This can't be shown by this version of ClearList.")
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
                extra
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .styledCard()
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("inbox-item-\(id)")
        .task(id: action.version) { load() }
    }

    @ViewBuilder
    private var notes: some View {
        let missing = understanding?["missing"]?.array?.compactMap(\.string) ?? []
        if !missing.isEmpty {
            Text("Not shown: \(missing.joined(separator: ", "))")
                .appFont(size: 13)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        ForEach(understanding?["contradictions"]?.array?.compactMap(\.string) ?? [], id: \.self) { line in
            Text(verbatim: line)
                .appFont(size: 13)
                .foregroundStyle(Color.warningText)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func load() {
        guard draft == nil, let payload else { return }
        let item = ListItem(name: "")
        item.isDraft = true
        item.factsJSON = InboxFacts.text(payload.facts)
        draft = item
        title = payload.title ?? ""
        note = payload.note ?? ""
        details.missing = understanding?["missing"]?.array?.compactMap(\.string) ?? []
    }

    private func keep(_ payload: InboxItemSave, _ draft: ListItem) {
        let correction: InboxJSON?
        do { correction = try InboxItemReview.correction(payload, title: title, note: note, draft: draft) }
        catch let error as InboxEditError { finished(.refused(error.message)); return }
        catch { finished(.refused(String(localized: "That can't be saved. Check the details."))); return }
        working = true
        Task {
            defer { working = false }
            finished(await store.choose(action, Destination(calendar: false, kind: "keep", id: nil), payload: correction))
        }
    }
}

// MARK: - item.set_details

struct InboxSetDetailsCard<Extra: View>: View {
    let action: InboxActionRow
    let store: InboxStore
    @Binding var working: Bool
    let finished: (InboxStore.ChoiceOutcome) -> Void
    @ViewBuilder let extra: Extra

    @Environment(\.modelContext) private var modelContext
    @State private var item: ListItem?
    @State private var lines: [InboxItemReview.Line] = []
    @State private var chosen: Set<String> = []
    @State private var loaded = false

    private var id: String { action.id.uuidString.lowercased() }
    private var payload: InboxSetDetails? { try? InboxPayloads.setDetails(action.applyPayload) }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let item, let target = ListViewSafety.available(item, in: modelContext) {
                Text("Details for \(target.name)")
                    .appFont(size: 17, weight: .semibold)
                    .fixedSize(horizontal: false, vertical: true)
                if lines.isEmpty {
                    Text("Nothing new was found.")
                        .appFont(size: 15)
                        .foregroundStyle(.secondary)
                }
                ForEach(lines) { line in offer(line) }
                if store.canChoose && !lines.isEmpty {
                    Button("Add to Item") { accept() }
                        .buttonStyle(.borderedProminent)
                        .frame(minHeight: 44)
                        .disabled(working || chosen.isEmpty)
                        .accessibilityIdentifier("inbox-accept-\(id)")
                }
            } else if loaded {
                Text("The item this is for isn't on this iPhone.")
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
            }
            extra
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .styledCard()
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("inbox-item-\(id)")
        .task(id: action.version) { load() }
    }

    private func offer(_ line: InboxItemReview.Line) -> some View {
        Toggle(isOn: Binding(get: { chosen.contains(line.id) },
                             set: { if $0 { chosen.insert(line.id) } else { chosen.remove(line.id) } })) {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: line.label)
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
                if let current = line.current {
                    Text("Now: \(current)").appFont(size: 15)
                    Text("New: \(line.new)").appFont(size: 15, weight: .medium)
                } else {
                    Text(verbatim: line.new).appFont(size: 15, weight: .medium)
                }
                if let known = ItemDetailText.known(line.part.new["basis"]?.string.flatMap(ItemFacts.Basis.init)) {
                    Text(known).appFont(size: 12).foregroundStyle(.secondary)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .frame(minHeight: 44)
        .accessibilityIdentifier("inbox-offer-\(id)-\(line.id)")
    }

    private func find(_ target: UUID) -> ListItem? {
        (try? modelContext.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == target })))?.first
    }

    private func load() {
        defer { loaded = true }
        guard let payload, let found = find(payload.itemID) else { item = nil; return }
        item = found
        lines = InboxItemReview.lines(payload, item: found)
        // What would replace something is never chosen beforehand.
        chosen = Set(lines.filter { !$0.isYours && $0.current == nil }.map(\.id))
    }

    private func accept() {
        guard let payload, let found = find(payload.itemID) else { load(); return }
        // The item is read again: what the person saw must still be what it holds.
        let now = InboxItemReview.lines(payload, item: found)
        let picked = now.filter { chosen.contains($0.id) }
        guard picked.count == chosen.count,
              picked.allSatisfy({ line in lines.contains { $0.id == line.id && $0.current == line.current } })
        else {
            lines = now
            chosen.formIntersection(now.filter { $0.current == nil }.map(\.id))
            finished(.refused(String(localized: "The item has changed. Check the values again.")))
            return
        }
        let accepted = InboxSetDetails(itemID: payload.itemID, checked: payload.checked, parts: picked.map(\.part))
        var json = accepted.json.object ?? [:]
        // Every accepted part says what it replaces, null for nothing.
        json["parts"] = .array(picked.map { line in
            var part = line.part.json.object ?? [:]
            part["old"] = line.part.old ?? .null
            return .object(part)
        })
        store.allowReplacing(action.id, Dictionary(picked.compactMap { line in
            line.slot.flatMap { slot in line.current.map { (slot.rawValue, $0) } }
        }, uniquingKeysWith: { first, _ in first }))
        working = true
        Task {
            defer { working = false }
            finished(await store.choose(action, Destination(calendar: false, kind: "item", id: payload.itemID.uuidString.lowercased()),
                                        payload: .object(json)))
        }
    }
}
