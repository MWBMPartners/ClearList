//
//  ViewsPantry.swift
//  Clearlist
//
//  What's at home (ClearList V2, BRIEF §2.7), opened from the recipe library: what the person has noted, to add, change
//  and remove. Words are OWNER REVIEW.
//
//  Identifiers: `pantry`, `pantry-add`, `pantry-row-<name>`, `pantry-still-<name>`, `pantry-menu-<name>`,
//  `pantry-form-name`, `pantry-form-quantity`, `pantry-form-day`, `pantry-form-save`, `pantry-form-cancel`.
//

import SwiftUI

struct PantryView: View {
    @State private var entries: [Pantry.Entry] = []
    @State private var editing: Pantry.Entry?

    private var today: String { MealWeek.day(.now) }

    var body: some View {
        let theme = Theme.current
        List {
            Section {
                if entries.isEmpty {
                    Text("Nothing noted yet. Add what you have, and shopping lists made from your meals will say “You may have this”.")
                        .appFont(size: 14).foregroundStyle(theme.textSecondary)
                        .frame(minHeight: 44)
                }
                ForEach(entries) { row($0, theme) }
                Button { editing = Pantry.Entry(id: UUID().uuidString.lowercased(), name: "", day: today) } label: {
                    Label("Add Something", systemImage: "plus")
                }
                .frame(minHeight: 44)
                .foregroundStyle(theme.accent)
                .disabled(entries.count >= Pantry.maxEntries)
                .accessibilityIdentifier("pantry-add")
            } footer: {
                Text("This is only what you have noted, kept on this device. Check before you rely on it.").sectionNote()
            }
            .styledRow()
        }
        .styledList()
        .frame(maxWidth: 720)
        .frame(maxWidth: .infinity)
        .styledCanvas()
        .accessibilityIdentifier("pantry")
        .navigationTitle("What’s at Home")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .sheet(item: $editing) { entry in
            PantryEntrySheet(entry: entry, isNew: !entries.contains { $0.id == entry.id }) { saved in
                PantryStore().save(saved)
                reload()
            }
        }
        .onAppear(perform: reload)
    }

    private func reload() { entries = PantryStore().entries() }

    private func row(_ entry: Pantry.Entry, _ theme: Theme) -> some View {
        HStack(spacing: 8) {
            Button { editing = entry } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(entry.name).appFont(size: 16).foregroundStyle(theme.text)
                    Text(Pantry.detail(entry, today: today)).appFont(size: 12).foregroundStyle(theme.textSecondary)
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("pantry-row-\(entry.name)")
            Menu {
                if entry.day != today {
                    Button {
                        var fresh = entry
                        fresh.day = today
                        PantryStore().save(fresh)
                        reload()
                    } label: { Label("Still Have It", systemImage: "checkmark") }
                        .accessibilityIdentifier("pantry-still-\(entry.name)")
                }
                Button { editing = entry } label: { Label("Change…", systemImage: "pencil") }
                Button(role: .destructive) {
                    PantryStore().remove(entry.id)
                    reload()
                } label: { Label("Remove", systemImage: "trash") }
            } label: {
                Image(systemName: "ellipsis").foregroundStyle(theme.textTertiary).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("More for \(entry.name)")
            .accessibilityIdentifier("pantry-menu-\(entry.name)")
        }
        .swipeActions {
            Button(role: .destructive) {
                PantryStore().remove(entry.id)
                reload()
            } label: { Label("Remove", systemImage: "trash") }
        }
    }
}

private struct PantryEntrySheet: View {
    let entry: Pantry.Entry
    let isNew: Bool
    let onSave: (Pantry.Entry) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var quantity: String
    @State private var date: Date

    init(entry: Pantry.Entry, isNew: Bool, onSave: @escaping (Pantry.Entry) -> Void) {
        self.entry = entry
        self.isNew = isNew
        self.onSave = onSave
        _name = State(initialValue: entry.name)
        _quantity = State(initialValue: entry.quantity)
        _date = State(initialValue: MealWeek.date(entry.day) ?? .now)
    }

    private var made: Pantry.Entry? {
        Pantry.entry(id: entry.id, name: name, quantity: quantity, day: MealWeek.day(date))
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            List {
                Section {
                    TextField("What is it? e.g. rice", text: $name, axis: .vertical)
                        .appFont(size: 17).frame(minHeight: 44)
                        .accessibilityIdentifier("pantry-form-name")
                    TextField("How much, e.g. 500 g (optional)", text: $quantity, axis: .vertical)
                        .appFont(size: 16).frame(minHeight: 44)
                        .accessibilityIdentifier("pantry-form-quantity")
                    DatePicker("Noted on", selection: $date, in: ...Date.now, displayedComponents: .date)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("pantry-form-day")
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle(isNew ? "Add to Home" : "Change")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("pantry-form-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") {
                        if let made { onSave(made) }
                        dismiss()
                    }
                    .disabled(made == nil)
                    .accessibilityIdentifier("pantry-form-save")
                }
            }
        }
        .tint(theme.accent)
        .appStyled()
    }
}
