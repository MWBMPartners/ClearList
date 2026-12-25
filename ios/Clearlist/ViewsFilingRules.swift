//
//  ViewsFilingRules.swift
//  Clearlist
//
//  Settings ▸ Smart Inbox ▸ Learned Rules, for things of any kind (ClearList V2 A12, UNI-03): where things like this
//  usually go, the rules the person wrote or accepted, each removable, and a reset. Kept on this device only. Words are
//  OWNER REVIEW.
//
//  Identifiers: `filing-agreed-<id>`, `filing-stop-<id>`, `filing-learned-<key>`, `filing-accept-<key>`, `filing-forget-<key>`, `filing-rule-<id>`,
//  `filing-remove-<id>`, `filing-add`, `filing-words`, `filing-list`, `filing-save`, `filing-reset`.
//

import SwiftData
import SwiftUI

struct FilingRuleSections: View {
    var store: InboxStore = .shared

    @State private var memory = FilingMemory()
    @State private var places: [DestinationContainer] = []
    @State private var adding = false
    @State private var confirmsReset = false
    @State private var editing: ClearList?
    @State private var lists: [(id: String, name: String)] = []
    /// For each list, the words it is also found by, and the items they came from.
    @State private var found: [(id: String, name: String, words: [String], items: Set<String>)] = []

    private func name(_ destination: Destination) -> String {
        InboxDestinationText.title(destination, name: places.first { $0.id == destination.id }?.name)
    }

    var body: some View {
        let learned = memory.learned(today: InboxLearningStore.today())
        if let agreed = memory.agreed, !agreed.isEmpty {
            Section {
                ForEach(agreed) { rule in
                    let about = rule.pattern.words(.library)
                    FilingRow(title: about, place: Destination(place: rule.place).map(name), id: "filing-agreed-\(rule.id)",
                              removing: "Ask again about \(about)", removeID: "filing-stop-\(rule.id)") {
                        change { $0.agreed?.removeAll { $0.id == rule.id } }
                    }
                }
            } header: {
                StyleSectionTitle(title: "Filed by Itself")
            } footer: {
                Text("You said yes to these. Remove one, or put something it filed elsewhere, and ClearList asks again. Kept only on this iPhone.").sectionNote()
            }
            .styledRow()
        }
        if !learned.isEmpty {
            Section {
                ForEach(learned, id: \.key) { rule in
                    VStack(alignment: .leading, spacing: 4) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: memory.words(rule)).appFont(size: 17, weight: .semibold)
                            Text(name(rule.choice)).appFont(size: 15)
                            Text("Chosen for things like it, in a row: \(rule.count)").sectionNote()
                        }
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("filing-learned-\(rule.key)")
                        HStack {
                            Button("Make It a Rule") { change { $0.accept(rule) } }
                                .accessibilityIdentifier("filing-accept-\(rule.key)")
                            Button("Forget", role: .destructive) { change { $0.forgetLearned(rule.key) } }
                                .accessibilityIdentifier("filing-forget-\(rule.key)")
                        }
                        .buttonStyle(.bordered)
                        .frame(minHeight: 44)
                    }
                    .padding(.vertical, 4)
                }
            } header: {
                StyleSectionTitle(title: "Where Things Usually Go")
            }
            .styledRow()
        }
        if !found.isEmpty {
            Section {
                ForEach(found, id: \.id) { list in
                    FilingRow(title: list.name, note: list.words.joined(separator: ", "), id: "filing-words-of-\(list.id)",
                              removing: "Forget the words for \(list.name)", removeID: "filing-forget-words-\(list.id)") {
                        change { $0.forgetWords(of: list.items) }
                    }
                }
            } header: {
                // One wording on both phones (strings_filing.xml `filing_words…`). OWNER REVIEW.
                StyleSectionTitle(title: "Words Your Lists Have Learned")
            } footer: {
                Text("From things you saved in these lists yourself. They only put a list higher in the suggestions.").sectionNote()
            }
            .styledRow()
        }
        ListAboutWordsSection(memory: memory, lists: lists, change: change, edit: { id in
            editing = store.places().lists.first { $0.id.uuidString.lowercased() == id }
        })
        Section {
            ForEach(memory.rules) { stored in
                FilingRow(title: "Things about \(stored.about)", place: name(stored.rule.target),
                          note: stored.rule.origin == "written" ? "Written by you" : "Accepted by you", id: "filing-rule-\(stored.id)",
                          removing: "Remove the rule for \(stored.about)", removeID: "filing-remove-\(stored.id)") {
                    change { $0.remove(rule: stored.id) }
                }
            }
            Button { adding = true } label: { Label("Add a Rule…", systemImage: "plus").frame(minHeight: 44) }
                .accessibilityIdentifier("filing-add")
            if !memory.rules.isEmpty || !memory.meaning.entries.isEmpty || !memory.chosen.isEmpty || memory.placed?.isEmpty == false
                || memory.about?.lists.values.contains(where: { !$0.words.isEmpty }) == true {
                Button("Reset Rules and What Was Learned", role: .destructive) { confirmsReset = true }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("filing-reset")
                    .confirmationDialog("Reset your rules and what was learned?", isPresented: $confirmsReset,
                                        titleVisibility: .visible) {
                        Button("Reset", role: .destructive) { change { $0 = $0.emptied() } }
                    }
            }
        } header: {
            StyleSectionTitle(title: "Your Rules")
        } footer: {
            Text("Kept only on this iPhone. A rule suggests a list first; you still save it yourself.").sectionNote()
        }
        .styledRow()
        .onAppear(perform: reload)
        .sheet(item: $editing, onDismiss: reload) { ListPurposeSheet(list: $0) }
        .sheet(isPresented: $adding) {
            FilingRuleSheet(places: places.filter { $0.kind != "group" }) { words, target in
                change { $0.write(words, target: target) }
            }
        }
    }

    private func reload() {
        memory = store.filingMemory.memory
        let loaded = store.places()
        let kept = InboxKeptList.id(for: loaded.scope).uuidString.lowercased()
        places = DestinationSuggest.eligible(loaded.containers).filter { $0.id != kept }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        lists = places.filter { $0.kind != "group" }.map { ($0.id, $0.name) }
        found = loaded.lists.compactMap { list in
            let id = list.id.uuidString.lowercased()
            guard id != kept else { return nil }
            var words: Set<String> = [], items: Set<String> = []
            for item in list.items where !item.isDeleted {
                for key in [item.id, item.sameItemID].compactMap({ $0?.uuidString.lowercased() }) {
                    if let under = memory.belongs?[key] { words.formUnion(under); items.insert(key) }
                }
            }
            return words.isEmpty ? nil : (id, list.name, words.sorted(), items)
        }.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    private func change(_ body: (inout FilingMemory) -> Void) {
        store.filingMemory.change(body)
        reload()
        ListAboutWatch.shared.start()   // the menu carries these words
    }
}

/// What a rule is about, where it sends things, and a bin: beside it, or under it at the largest text, where it would break a name.
private struct FilingRow: View {
    let title: String
    var place: String?
    var note: String?
    let id: String
    let removing: String
    let removeID: String
    let remove: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let row = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout())
        row {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: title).appFont(size: 17, weight: .semibold)
                if let place { Text(verbatim: place).appFont(size: 15) }
                if let note { Text(verbatim: note).sectionNote() }
            }
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier(id)
            Button(role: .destructive, action: remove) {
                Image(systemName: "trash").frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(removing)
            .accessibilityIdentifier(removeID)
        }
    }
}

private struct FilingRuleSheet: View {
    let places: [DestinationContainer]
    let save: (String, Destination) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var words = ""
    @State private var target: String?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    TextField("For example: tiles", text: $words)
                        .frame(minHeight: 44)
                        .accessibilityLabel("Things about")
                        .accessibilityIdentifier("filing-words")
                } header: {
                    StyleSectionTitle(title: "Things About")
                } footer: {
                    Text("One word or a short phrase.").sectionNote()
                }
                .styledRow()
                Section {
                    Picker("Suggest This List", selection: $target) {
                        Text("Choose…").tag(String?.none)
                        ForEach(places, id: \.id) { Text($0.name).tag(Optional($0.id)) }
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("filing-list")
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Add a Rule")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        if let place = places.first(where: { $0.id == target }) {
                            save(words, Destination(calendar: false, kind: place.kind, id: place.id))
                        }
                        dismiss()
                    }
                    .disabled(target == nil || ListPurpose.words(words).isEmpty)
                    .accessibilityIdentifier("filing-save")
                }
            }
        }
        .appStyled()
    }
}
