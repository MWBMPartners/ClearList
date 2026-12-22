//
//  ViewsListDetailsMenu.swift
//  Clearlist
//
//  The list's menu for its items' details (ClearList V2 A12): what each row shows, and sorting and filtering by it.
//  Words are OWNER REVIEW. Identifiers: `list-details`, `list-details-reset`.
//

import SwiftUI

struct ListDetailsMenu: View {
    let items: [ListItem]
    @Binding var choice: ListDetailChoice
    @Binding var filter: ListDetailFilter?

    var body: some View {
        let names = ListDetails.names(items)
        Menu {
            Menu("Show on Rows") {
                ForEach(names, id: \.self) { name in
                    Toggle(name, isOn: Binding(
                        get: { choice.rows.contains { ItemFacts.plain($0) == ItemFacts.plain(name) } },
                        set: { _ in choice.toggleRow(name) }))
                }
            }
            Picker("Sort by Detail", selection: $choice.sort) {
                Text("List Order").tag(String?.none)
                ForEach(keys(names), id: \.key) { Text($0.words).tag(Optional($0.key)) }
            }
            .pickerStyle(.menu)
            if choice.sort != nil {
                Toggle("Reverse Order", isOn: $choice.descending)
            }
            Menu("Filter") {
                ForEach(keys(names), id: \.key) { by in
                    Menu(by.words) {
                        ForEach(ListDetails.values(items, by: by.key), id: \.key) { value in
                            Toggle(value.words, isOn: Binding(
                                get: { filter == ListDetailFilter(by: by.key, key: value.key) },
                                set: { filter = $0 ? ListDetailFilter(by: by.key, key: value.key) : nil }))
                        }
                    }
                }
            }
            if !choice.isDefault || filter != nil {
                Button("Show as Usual") {
                    choice = ListDetailChoice()
                    filter = nil
                }
                .accessibilityIdentifier("list-details-reset")
            }
        } label: {
            Label("Details", systemImage: "list.bullet.rectangle")
        }
        .accessibilityIdentifier("list-details")
    }

    private func keys(_ names: [String]) -> [(key: String, words: String)] {
        [(ListDetailChoice.status, String(localized: "Status")), (ListDetailChoice.date, String(localized: "Date"))]
            + names.map { (ListDetailChoice.fieldPrefix + $0, $0) }
    }
}
