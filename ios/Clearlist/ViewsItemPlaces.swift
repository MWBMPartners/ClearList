//
//  ViewsItemPlaces.swift
//  Clearlist
//
//  On an item's page (ClearList V2 A12, UNI-04): where else it shows, where its details are, and "Show in Another List".
//  A shared list first shows the parts that would go, to be approved. Words are OWNER REVIEW. Android:
//  `ItemPlacesSection.kt`.
//
//  Identifiers: `item-places`, `item-show-in`, `item-show-in-<list name>`, `shared-part-<id>`, `shared-confirm`.
//

import SwiftData
import SwiftUI

struct ItemPlacesSection: View {
    let item: ListItem
    let readOnly: Bool

    @Environment(\.modelContext) private var modelContext
    @State private var places = ItemPlaces.Places()
    @State private var targets: [ClearList] = []
    @State private var sharing: ClearList?

    var body: some View {
        let canAdd = !readOnly && item.sameItemID == nil && !targets.isEmpty
        VStack(alignment: .leading, spacing: 8) {
            if let keptIn = places.keptIn {
                Text("Details are kept in \(keptIn)").appFont(size: 15)
            }
            if !places.alsoIn.isEmpty {
                Text("Also in \(places.alsoIn.formatted(.list(type: .and)))").appFont(size: 15)
                Text("Removing it from one list leaves the others.").sectionNote()
            }
            if canAdd {
                Menu {
                    ForEach(targets) { target in
                        Button(target.isSharedRemotely ? String(localized: "\(target.name) (shared)") : target.name) {
                            if target.isSharedRemotely { sharing = target }
                            else {
                                ItemPlaces.show(item, in: target, context: modelContext)
                                load()
                            }
                        }
                        .accessibilityIdentifier("item-show-in-\(target.name)")
                    }
                } label: {
                    Label("Show in Another List", systemImage: "rectangle.stack.badge.plus")
                        .appFont(size: 15, weight: .medium)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("item-show-in")
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, canAdd || !places.isEmpty ? 14 : 0)
        .padding(.vertical, canAdd || !places.isEmpty ? 4 : 0)
        .frame(maxWidth: .infinity, alignment: .leading)
        .modifier(CardIf(shown: canAdd || !places.isEmpty))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("item-places")
        .onAppear(perform: load)
        .sheet(item: $sharing) { target in
            SharedPartsSheet(item: item, target: target, confirm: "Add") { keep in
                ItemPlaces.show(item, in: target, keep: keep, context: modelContext)
                load()
            }
        }
    }

    private struct CardIf: ViewModifier {
        let shown: Bool
        func body(content: Content) -> some View {
            if shown { content.styledCard() } else { content }
        }
    }

    private func load() {
        guard ListViewSafety.isAvailable(item, in: modelContext) else { return }
        places = ItemPlaces.places(of: item, in: modelContext)
        targets = ItemPlaces.targets(for: item, in: modelContext)
    }
}

/// What a shared list would get, part by part, before anything is put there.
struct SharedPartsSheet: View {
    let item: ListItem
    let target: ClearList
    let confirm: LocalizedStringKey
    let done: (Set<String>) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var left: Set<String> = []

    var body: some View {
        let facts = item.details
        let parts = facts.shareableParts
        NavigationStack {
            List {
                Section {
                    Text(item.name).appFont(size: 17, weight: .semibold)
                    ForEach(parts, id: \.self) { part in
                        Toggle(isOn: Binding(get: { !left.contains(part) },
                                             set: { if $0 { left.remove(part) } else { left.insert(part) } })) {
                            Text(verbatim: Self.words(part, facts)).appFont(size: 15)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("shared-part-\(part)")
                    }
                } header: {
                    StyleSectionTitle(title: "Everyone on \(target.name) will see")
                } footer: {
                    Text("Your notes, photos, price and where a photo was taken stay with you.").sectionNote()
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle(target.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(confirm) {
                        done(Set(parts).subtracting(left))
                        dismiss()
                    }
                    .accessibilityIdentifier("shared-confirm")
                }
            }
        }
        .appStyled()
    }

    static func words(_ part: String, _ facts: ItemFacts) -> String {
        let pieces = part.split(separator: ":", maxSplits: 1).map(String.init)
        let id = pieces.count > 1 ? pieces[1] : ""
        switch pieces[0] {
        case "type": return String(localized: "What it is: \(facts.type ?? "")")
        case "summary": return facts.summary ?? ""
        case "concepts": return String(localized: "Words for it: \(facts.concepts.joined(separator: ", "))")
        case "look": return String(localized: "Its icon")
        case "status": return facts.status.map { ItemDetailText.status($0.value) } ?? ""
        case "fields":
            return facts.fields.first { $0.id == id }.map { "\($0.label): \(ItemDetailText.value($0))" } ?? ""
        case "dates":
            return facts.dates.first { $0.id == id }.map { "\(ItemDetailText.role($0.role)): \(ItemDetailText.date($0.when))" } ?? ""
        case "places": return facts.places.first { $0.id == id }.map(ItemDetailText.place) ?? ""
        case "links": return facts.links.first { $0.id == id }.map { ItemFacts.host($0.url) ?? $0.url } ?? ""
        default: return part
        }
    }
}
