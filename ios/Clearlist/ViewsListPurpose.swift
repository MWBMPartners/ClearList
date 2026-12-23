//
//  ViewsListPurpose.swift
//  Clearlist
//
//  What a list is for (ClearList V2 A12, UNI-03): written by the person, or a marked suggestion from what is in it,
//  accepted in one tap. Used on this device to suggest where new things go. And "Kept for later": the suggestion of a
//  list for related things, and moving one out in one tap. Words are OWNER REVIEW. Android: `ListSmart.kt`.
//
//  Identifiers: `list-purpose`, `list-purpose-field`, `list-purpose-suggestion`, `list-purpose-remove`,
//  `list-purpose-save`; `cluster-name`, `cluster-remove-<name>`, `cluster-make`, `cluster-not-now`, `cluster-undo`,
//  `kept-move-to-<name>`, `kept-move-<name>`, `kept-undo`.
//

import SwiftData
import SwiftUI

nonisolated extension ListPurpose {
    static let maxPurpose = 280

    /// A purpose from what is in the list: the words most items share, at most three. `concepts`: each item's own.
    /// Nil when nothing is shared. Android: `ListExtras.suggestedPurpose`, on ListPurposeSuggestionVectors.json.
    static func suggestedPurpose(_ concepts: [[String]]) -> String? {
        var counts: [String: Int] = [:]
        for item in concepts {
            var seen: Set<String> = []
            for concept in item where seen.insert(concept).inserted { counts[concept.lowercased(), default: 0] += 1 }
        }
        let shared = counts.filter { $0.value >= 2 }
            .sorted { a, b in a.value != b.value ? a.value > b.value : a.key.utf8.lexicographicallyPrecedes(b.key.utf8) }
        let words = shared.prefix(3).map(\.key).joined(separator: ", ")
        return words.isEmpty ? nil : String(words.prefix(maxPurpose))
    }
}

struct ListPurposeSheet: View {
    let list: ClearList
    var reader: ListAboutReader = .shared
    var store: () -> FilingMemoryStore = { InboxStore.shared.filingMemory }

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @State private var text = ""
    @State private var accepted = false

    static func offered(_ list: ClearList) -> Bool {
        !list.isTemplate && !list.isGroup && !list.isTripNode && !InboxKeptList.isKeptPrivate(list)
            && (!list.isSharedViewer || list.purpose?.isEmpty == false)
    }

    /// Where an accepted suggestion is remembered, to say where the words came from.
    private var suggestedKey: String { "clearlist.purpose.suggested.\(list.id.uuidString.lowercased())" }

    private var suggestion: String? {
        ListPurpose.suggestedPurpose(list.items.filter { !$0.isDeleted }.map(\.details.concepts))
    }

    var body: some View {
        let readOnly = list.isSharedViewer
        NavigationStack {
            List {
                Section {
                    TextField("For example: places to eat in Lisbon", text: Binding(
                        get: { text }, set: { text = String($0.prefix(ListPurpose.maxPurpose)); accepted = false }), axis: .vertical)
                        .appFont(size: 17)
                        .frame(minHeight: 44)
                        .disabled(readOnly)
                        .accessibilityLabel("What this list is for")
                        .accessibilityIdentifier("list-purpose-field")
                    if !text.isEmpty {
                        Text(accepted ? "Suggested from what’s in the list" : list.isSharedRemotely ? "Written for this list" : "Written by you")
                            .sectionNote()
                        if !readOnly {
                            Button("Remove", role: .destructive) { text = ""; accepted = false }
                                .frame(minHeight: 44)
                                .accessibilityIdentifier("list-purpose-remove")
                        }
                    } else if !readOnly, let suggestion {
                        Button { save(suggestion, suggested: true) } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Label("Suggested from what’s in the list", systemImage: "sparkles")
                                    .appFont(size: 12, weight: .semibold)
                                    .foregroundStyle(.secondary)
                                Text(verbatim: suggestion).appFont(size: 17)
                            }
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .accessibilityHint("Uses this as what the list is for")
                        .accessibilityIdentifier("list-purpose-suggestion")
                    }
                } footer: {
                    // While the AI may see the list, these words go with its name: say so.
                    Text(reader.isOn && !reader.isPrivate(list) ? ListAboutText.purposeSeen(shared: list.isSharedRemotely)
                         : list.isSharedRemotely
                         ? "Used on this iPhone to suggest where new things go. Everyone on the list can read it."
                         : "Used on this iPhone to suggest where new things go.").sectionNote()
                }
                .styledRow()
                if V2Flags.shell() {
                    ListAccessSections(listID: list.id.uuidString.lowercased(), name: list.name, reader: reader, store: store())
                }
            }
            .styledList()
            .navigationTitle("What this list is for")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                if !readOnly {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") { save(text, suggested: accepted) }
                            .accessibilityIdentifier("list-purpose-save")
                    }
                }
            }
        }
        .appStyled()
        .presentationDetents([.medium, .large])
        .onAppear {
            reader.refresh()
            text = list.purpose ?? ""
            accepted = !text.isEmpty && UserDefaults.standard.string(forKey: suggestedKey) == text
        }
    }

    private func save(_ words: String, suggested: Bool) {
        defer { dismiss() }
        let clean = words.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard ListViewSafety.isAvailable(list, in: modelContext), !list.isSharedViewer, clean != (list.purpose ?? "") else { return }
        if suggested { UserDefaults.standard.set(clean, forKey: suggestedKey) }
        else { UserDefaults.standard.removeObject(forKey: suggestedKey) }
        // "" says it was taken away, so the server drops it too.
        list.purpose = String(clean.prefix(ListPurpose.maxPurpose))
        list.markAsUpdated()
    }
}

// MARK: - "Kept for later"

/// The kept list's own state: what moved last, and a move to a shared list waiting for approval.
@Observable @MainActor
final class KeptForLaterModel {
    struct Sharing: Identifiable {
        let item: ListItem
        let target: ClearList
        var id: UUID { item.id }
    }

    var moved: ItemPlaces.Move?
    var made: (list: ClearList, moves: [ItemPlaces.Move])?
    var sharing: Sharing?
    /// Where each item most likely goes: only what the filing rules would preselect.
    var best: [UUID: UUID] = [:]
    var cluster: RelatedCluster.Suggestion?

    func move(_ item: ListItem, to target: ClearList, context: ModelContext) {
        // Others would see it, so what goes is shown first.
        if target.isSharedRemotely { sharing = Sharing(item: item, target: target) }
        else { done(ItemPlaces.move(item, to: target, context: context)) }
    }

    func done(_ move: ItemPlaces.Move?) {
        guard let move else { return }
        (moved, made) = (move, nil)
        learn(move, undo: false)
        AccessibilityNotification.Announcement("Moved to \(move.place). Undo available.").post()
    }

    /// The person placed it themselves: things like it are learned to go there, once, and Undo takes that back
    /// (Android: `ListExtras.move`). A list made from a suggestion teaches nothing: its items weren't placed one by one.
    private func learn(_ move: ItemPlaces.Move, undo: Bool) {
        guard let target = move.copy?.list ?? move.item.list else { return }
        let scope = SupabaseManager.shared.accountScope
        let meaning = CaptureMeaning(move.item.details, title: move.item.name)
        func destination(_ list: ClearList) -> Destination {
            Destination(calendar: false, kind: InboxPlaces.kind(of: list), id: list.id.uuidString.lowercased())
        }
        InboxStore.shared.filingMemory.change {
            if undo { $0.unmoved(meaning, account: scope, to: destination(target)) }
            else {
                $0.moved(meaning, account: scope, item: move.item.id, from: destination(move.from), to: destination(target),
                         today: InboxLearningStore.today())
            }
        }
    }

    func refresh(_ list: ClearList, context: ModelContext) {
        let scope = SupabaseManager.shared.accountScope
        let memory = InboxStore.shared.filingMemory.memory
        let places = InboxPlaces.load(context, scope: scope, canAdd: { ItemPlaces.canAdd(to: $0) })
        let containers = DestinationSuggest.eligible(places.containers)
            .filter { ($0.kind == "list" || $0.kind == "project") && $0.id != list.id.uuidString.lowercased() }
        let profiles = InboxChoiceModel.profiles(places, ids: Set(containers.map(\.id)), memory: memory)
        let items = list.items.filter { !$0.isDeleted && !$0.isChecked }
        let today = TripTime.localDate(Date(), zone: .autoupdatingCurrent)
        best = Dictionary(items.compactMap { item -> (UUID, UUID)? in
            let result = DestinationSuggest.suggest(DestinationInput(
                type: DestinationItemType.notSure.rawValue, title: item.name, containers: containers, today: today,
                capture: CaptureContext(meaning: CaptureMeaning(item.details, title: item.name), rules: memory.rules.map(\.rule),
                                        profiles: profiles, account: scope,
                                        learned: MeaningLearningState(account: scope, state: memory.meaning))))
            guard result.preselect, let id = result.suggestions.first?.id.flatMap(UUID.init(uuidString:)) else { return nil }
            return (item.id, id)
        }, uniquingKeysWith: { first, _ in first })
        cluster = RelatedCluster.find(items.map { item in
            let details = item.details
            // Everything here was kept by the person's own tap.
            return KeptItem(id: item.id.uuidString.lowercased(), title: item.name, type: details.type,
                            concepts: details.concepts, confirmed: true)
        }, profiles: profiles, dismissed: memory.refused)
    }

    /// The suggested list, with what the person left in it.
    func makeList(name: String, items: [ListItem], context: ModelContext) {
        let list = ClearList(name: name, emoji: "📌", listType: .general)
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        let moves = items.compactMap { ItemPlaces.move($0, to: list, context: context) }
        (made, moved, cluster) = ((list, moves), nil, nil)
        AccessibilityNotification.Announcement("Made \(name). Undo available.").post()
    }

    func undo(context: ModelContext) {
        if let moved { learn(moved, undo: true); ItemPlaces.undo(moved, context: context) }
        if let made {
            made.moves.forEach { ItemPlaces.undo($0, context: context) }
            // Anything added to it since stays, and so does the list.
            if !made.list.isDeleted && made.list.items.isEmpty { context.delete(made.list) }
        }
        (moved, made) = (nil, nil)
    }
}

/// The top of "Kept for later": the Undo of the last move, and one suggestion of a list.
struct KeptForLaterSection: View {
    let list: ClearList
    let model: KeptForLaterModel

    @Environment(\.modelContext) private var modelContext
    @State private var name = ""
    @State private var removed: Set<String> = []

    private var members: [ListItem] {
        guard let cluster = model.cluster else { return [] }
        let byID = Dictionary(list.items.map { ($0.id.uuidString.lowercased(), $0) }, uniquingKeysWith: { first, _ in first })
        return cluster.items.filter { !removed.contains($0) }.compactMap { byID[$0] }
    }

    var body: some View {
        Group {
            if let done = model.made?.list.name ?? model.moved?.place {
                HStack {
                    Text("Moved to \(done)").appFont(size: 15).fixedSize(horizontal: false, vertical: true)
                    Spacer()
                    Button("Undo") { model.undo(context: modelContext) }
                        .appFont(size: 15, weight: .semibold)
                        .frame(minWidth: 44, minHeight: 44)
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("kept-undo")
                }
                .padding(.horizontal, 12)
                .styledCard()
            }
            if let cluster = model.cluster, !members.isEmpty { offer(cluster) }
        }
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .task(id: list.items.map(\.id)) { model.refresh(list, context: modelContext) }
        .onChange(of: model.cluster?.key, initial: true) { _, _ in
            name = model.cluster.map { $0.shared.prefix(1).uppercased() + $0.shared.dropFirst() } ?? ""
            removed = []
        }
    }

    private func offer(_ cluster: RelatedCluster.Suggestion) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("Suggested", systemImage: "sparkles")
                .appFont(size: 12, weight: .semibold)
                .foregroundStyle(.secondary)
            Text("These all seem to be about \(cluster.shared). Put them in a list of their own?")
                .appFont(size: 15)
                .fixedSize(horizontal: false, vertical: true)
            TextField("Name", text: $name)
                .appFont(size: 17, weight: .semibold)
                .frame(minHeight: 44)
                .accessibilityLabel("Name of the new list")
                .accessibilityIdentifier("cluster-name")
            ForEach(members) { item in
                HStack {
                    Text(item.name).appFont(size: 15).fixedSize(horizontal: false, vertical: true)
                    Spacer()
                    Button { removed.insert(item.id.uuidString.lowercased()) } label: {
                        Image(systemName: "minus.circle").frame(width: 44, height: 44).contentShape(Rectangle())
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("Leave out \(item.name)")
                    .accessibilityIdentifier("cluster-remove-\(item.name)")
                }
            }
            ViewThatFits(in: .horizontal) {
                HStack { choices(cluster) }
                VStack(alignment: .leading) { choices(cluster) }
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .styledCard()
    }

    @ViewBuilder
    private func choices(_ cluster: RelatedCluster.Suggestion) -> some View {
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        Button("Make List") { model.makeList(name: clean, items: members, context: modelContext) }
            .buttonStyle(.borderedProminent)
            .frame(minHeight: 44)
            .disabled(clean.isEmpty)
            .accessibilityIdentifier("cluster-make")
        Button("Not Now") {
            InboxStore.shared.filingMemory.change { $0.refuse(cluster.key) }
            model.cluster = nil
        }
        .buttonStyle(.bordered)
        .frame(minHeight: 44)
        .accessibilityIdentifier("cluster-not-now")
    }
}

/// Under a kept item: the suggested place in one tap, and every other.
struct KeptMoveBar: View {
    let item: ListItem
    let model: KeptForLaterModel

    @Environment(\.modelContext) private var modelContext

    var body: some View {
        let targets = ItemPlaces.targets(for: item, in: modelContext)
        let best = targets.first { $0.id == model.best[item.id] }
        if !targets.isEmpty {
            ViewThatFits(in: .horizontal) {
                HStack { buttons(targets, best) }
                VStack(alignment: .leading) { buttons(targets, best) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
        }
    }

    @ViewBuilder
    private func buttons(_ targets: [ClearList], _ best: ClearList?) -> some View {
        if let best {
            Button { model.move(item, to: best, context: modelContext) } label: {
                Label("Move to \(best.name)", systemImage: "sparkles")
                    .appFont(size: 14, weight: .medium)
                    .frame(minHeight: 44)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("Suggested: move \(item.name) to \(best.name)")
            .accessibilityIdentifier("kept-move-to-\(item.name)")
        }
        Menu {
            ForEach(targets) { target in
                Button(target.isSharedRemotely ? String(localized: "\(target.name) (shared)") : target.name) {
                    model.move(item, to: target, context: modelContext)
                }
            }
        } label: {
            Label("Move…", systemImage: "arrow.right.square")
                .appFont(size: 14, weight: .medium)
                .frame(minHeight: 44)
        }
        .buttonStyle(.borderless)
        .accessibilityLabel("Move \(item.name)")
        .accessibilityIdentifier("kept-move-\(item.name)")
    }
}

struct KeptForLaterPresentations: ViewModifier {
    @Bindable var model: KeptForLaterModel
    @Environment(\.modelContext) private var modelContext

    func body(content: Content) -> some View {
        content.sheet(item: $model.sharing) { sharing in
            SharedPartsSheet(item: sharing.item, target: sharing.target, confirm: "Move") { keep in
                model.done(ItemPlaces.move(sharing.item, to: sharing.target, keep: keep, context: modelContext))
            }
        }
    }
}
