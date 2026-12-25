//
//  ViewsPantry.swift
//  Clearlist
//
//  What's at home (ClearList V2, BRIEF §2.7), opened from the recipes: what is probably there, worked out from how often
//  things are bought (the owner, 25 December 2026), then what the person has noted. It says nothing until enough is known
//  (`AtHome`). Words are OWNER REVIEW.
//
//  Identifiers: `pantry`, `pantry-thing-<name>`, `pantry-buy-<name>`, `pantry-still-<name>`, `pantry-gone-<name>`,
//  `pantry-add`, `pantry-row-<name>`, `pantry-form-name`, `pantry-form-quantity`, `pantry-form-day`, `pantry-form-save`,
//  `pantry-form-cancel`.
//

import SwiftData
import SwiftUI

struct PantryView: View {
    @Environment(\.modelContext) private var modelContext
    @Query private var allLists: [ClearList]

    @State private var page = AtHome.Page()
    @State private var editing: Pantry.Entry?

    private var today: String { MealWeek.day(.now) }
    private var groceries: ClearList? { ClearList.forShopping(allLists, in: modelContext).first { $0.listType == .grocery } }

    var body: some View {
        let theme = Theme.current
        let listed = Set((groceries?.orderedItems ?? []).filter { !$0.isChecked }.map { Kitchen.key($0.name) })
        PageScroll {
            PageTitle("What’s at Home", detail: page.isReady ? "Worked out from how often you buy things. An estimate, not a count."
                : "Only what you have noted, kept on this device.")
            if !page.enough.isEmpty {
                PageSection("Likely enough") {
                    ForEach(page.enough) { thing in
                        menu(thing.name, "pantry-thing-\(thing.name)") { said(thing.name, isLow: false, listed: listed) } label: {
                            PageRow(name(thing), detail: thing.text) { PageLevel(left: Double(thing.left) / 100) }
                        }
                    }
                }
            }
            if !page.low.isEmpty {
                PageSection("Running low") {
                    ForEach(page.low) { thing in
                        HStack(spacing: 8) {
                            menu(thing.name, "pantry-thing-\(thing.name)") { said(thing.name, isLow: true, listed: listed) } label: {
                                PageRow(name(thing), detail: thing.text) {}
                            }
                            if listed.contains(thing.id) {
                                Text("On your list").appFont(size: theme.noteSize).foregroundStyle(theme.textSecondary)
                            } else {
                                Button { buy(thing.name) } label: { PageTag("Add").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle()) }
                                    .buttonStyle(.plain)
                                    .accessibilityLabel("Add \(thing.name) to \(groceries?.name ?? "Groceries")")
                                    .accessibilityIdentifier("pantry-buy-\(thing.name)")
                            }
                        }
                    }
                }
            }
            PageSection("You noted", note: "Check before you rely on it.") {
                ForEach(page.noted) { entry in
                    menu(entry.name, "pantry-row-\(entry.name)") {
                        if entry.day != today { still(entry) }
                        Button { editing = entry } label: { Label("Change…", systemImage: "pencil") }
                        Button(role: .destructive) {
                            PantryStore().remove(entry.id)
                            reload()
                        } label: { Label("Remove", systemImage: "trash") }
                    } label: {
                        PageRow(entry.name, detail: Pantry.detail(entry, today: today)) { PageChevron(symbol: "ellipsis") }
                    }
                }
                PageAction("Add Something", symbol: "plus") {
                    editing = Pantry.Entry(id: UUID().uuidString.lowercased(), name: "", day: today)
                }
                .disabled(page.noted.count >= Pantry.maxEntries)
                .accessibilityIdentifier("pantry-add")
            }
        }
        .accessibilityIdentifier("pantry")
        .navigationTitle("What’s at Home")
        .toolbar(removing: .title)
        .inlineTitle()
        .sheet(item: $editing) { entry in
            PantryEntrySheet(entry: entry, isNew: entry.name.isEmpty) { saved in
                PantryStore().save(saved)
                reload()
            }
        }
        .onAppear(perform: reload)
    }

    private func reload() { withAnimation { page = AtHome.page(in: modelContext) } }

    private func name(_ thing: AtHome.Thing) -> String { thing.name.prefix(1).uppercased() + thing.name.dropFirst() }

    private func menu(_ name: String, _ identifier: String, @ViewBuilder items: () -> some View, @ViewBuilder label: () -> some View) -> some View {
        Menu(content: items, label: label)
            .buttonStyle(.plain)
            .accessibilityHint("Says whether you still have it")
            .accessibilityIdentifier(identifier)
    }

    /// The person's word on something estimated: it holds until they next buy it.
    @ViewBuilder private func said(_ name: String, isLow: Bool, listed: Set<String>) -> some View {
        if isLow {
            Button { say(name, gone: false) } label: { Label("Still Have It", systemImage: "checkmark") }
                .accessibilityIdentifier("pantry-still-\(name)")
        }
        Button { say(name, gone: true) } label: { Label("Used Up", systemImage: "xmark.bin") }.accessibilityIdentifier("pantry-gone-\(name)")
        if !listed.contains(Kitchen.key(name)) {
            Button { buy(name) } label: { Label("Add to \(groceries?.name ?? "Groceries")", systemImage: "cart.badge.plus") }
        }
    }

    private func still(_ entry: Pantry.Entry) -> some View {
        Button {
            var fresh = entry
            fresh.day = today
            PantryStore().save(fresh)
            reload()
        } label: { Label("Still Have It", systemImage: "checkmark") }
            .accessibilityIdentifier("pantry-still-\(entry.name)")
    }

    private func say(_ name: String, gone: Bool) {
        PantryStore().say(name, gone: gone, day: today)
        reload()
    }

    private func buy(_ name: String) {
        let list = groceries ?? ClearList.newGroceryList(named: "Groceries", in: modelContext)
        _ = ListDetailView.addItem(named: name, to: list, smartSuggestions: true, in: modelContext)
        try? modelContext.save()
        AccessibilityNotification.Announcement("Added to \(list.name)").post()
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
            PageScroll {
                PageCard {
                    TextField("What is it? e.g. rice", text: $name, axis: .vertical)
                        .appFont(size: theme.bodySize).frame(minHeight: theme.rowHeight)
                        .accessibilityIdentifier("pantry-form-name")
                    TextField("How much, e.g. 500 g (optional)", text: $quantity, axis: .vertical)
                        .appFont(size: theme.bodySize).frame(minHeight: theme.rowHeight)
                        .accessibilityIdentifier("pantry-form-quantity")
                    PageField("Noted on") {
                        DatePicker("Noted on", selection: $date, in: ...Date.now, displayedComponents: .date)
                            .labelsHidden()
                            .accessibilityIdentifier("pantry-form-day")
                    }
                }
            }
            .navigationTitle(isNew ? "Add to Home" : "Change")
            .inlineTitle()
            .sheetButtons("Save", disabled: made == nil, cancelID: "pantry-form-cancel", confirmID: "pantry-form-save", cancel: { dismiss() }) {
                if let made { onSave(made) }
                dismiss()
            }
        }
        .tint(theme.accent)
        .appStyled()
    }
}
