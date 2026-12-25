//
//  ViewsShoppingSheet.swift
//  Clearlist
//
//  What a week's meals, or one recipe, would change on a grocery list (ClearList V2 Phase 6). It is a suggestion:
//  nothing is written until the person taps the button, only ticked rows are done, their own items are left as they
//  are, and a removal starts unticked. What they likely have already is apart, in grey, and is added only once they have
//  checked and tapped it (the owner, 25 December 2026). Words are OWNER REVIEW.
//
//  Identifiers: `shopping-sheet`, `shopping-list`, `shopping-row-<name>`, `shopping-apply`, `shopping-cancel`.
//

import SwiftData
import SwiftUI

struct ShoppingSheet: View {
    private enum Source {
        case recipe(RecipeDocument, name: String, servings: Int?)
        case plan(ClearList, days: [String])
    }

    private let source: Source

    init(document: RecipeDocument, recipeName: String, servings: Int?) {
        source = .recipe(document, name: recipeName, servings: servings)
    }

    init(plan: ClearList, days: [String]) { source = .plan(plan, days: days) }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query private var allLists: [ClearList]

    /// Nil: a new list, made only when the person taps the button.
    @State private var targetID: UUID?
    @State private var meals: [MealShopping.Meal] = []
    /// Each meal's recipe name, by meal id.
    @State private var names: [String: String] = [:]
    @State private var dietary: [String: [RecipeDocument.DietaryNote]] = [:]
    @State private var leftOut: [String] = []
    @State private var loaded = false
    /// Why they likely have enough of an ingredient, by its key: it waits under Check First.
    @State private var enough: [String: String] = [:]
    /// What was bought lately, by ingredient key: said beside a line, which stays ticked.
    @State private var atHome: [String: Kitchen.Hint] = [:]
    /// What the person has noted at home, by ingredient key: said beside a line, which stays ticked.
    @State private var pantry: [String: Pantry.Entry] = [:]
    /// Rows ticked differently from how they start.
    @State private var flipped: Set<String> = []
    @State private var errorText: String?
    @State private var working = false

    private var plan: ClearList? { if case .plan(let plan, _) = source { plan } else { nil } }
    private var planner: MealPlanner? { plan.map { MealPlanner(plan: $0, context: modelContext) } }

    private var lists: [ClearList] { ClearList.forShopping(allLists, in: modelContext) }

    private var target: ClearList? { lists.first { $0.id == targetID } }
    private var newListName: String { plan.map { "\($0.name) shopping" } ?? "Groceries" }
    private var link: UUID? { target.flatMap { planner?.shoppingLink($0) } }

    /// What a shared list's other people will see; nothing for a list of one's own. A recipe's name goes on the items
    /// it adds; a plan's shopping sends none. OWNER REVIEW.
    static func sharedNotice(shared: Bool, fromRecipe: Bool) -> String? {
        guard shared else { return nil }
        return fromRecipe ? "Others on this list will see these changes, and the recipe's name."
            : "Others on this list will see these changes."
    }

    var body: some View {
        let theme = Theme.current
        let result = loaded ? MealShoppingList(context: modelContext).proposal(meals, on: target, link: link) : nil
        let chosen = (result?.entries ?? []).filter(isTicked)
        NavigationStack {
            PageScroll {
                if let errorText { PageNote(errorText, isWarning: true) }
                VStack(alignment: .leading, spacing: 8) {
                    PageCard {
                        PageField("List") {
                            Picker("List", selection: $targetID) {
                                Text("New: \(newListName)").tag(UUID?.none)
                                ForEach(lists, id: \.id) { Text($0.name).tag(UUID?.some($0.id)) }
                            }
                            .labelsHidden()
                            .accessibilityIdentifier("shopping-list")
                        }
                    }
                    if let notice = Self.sharedNotice(shared: target?.isSharedRemotely == true, fromRecipe: plan == nil) {
                        PageNote(notice).accessibilityIdentifier("shopping-shared")
                    }
                }
                if let result {
                    section("To buy", result.entries.filter { $0.kind == .add && !isAtHome($0) }, theme)
                    section("Check first", result.entries.filter(isAtHome), theme,
                            note: "You likely have enough of these. Have a look, and tap any you need.")
                    section("Change", result.entries.filter { $0.kind == .change }, theme)
                    section("No longer needed", result.entries.filter { $0.kind == .remove }, theme)
                    section("Already on the list", result.entries.filter { $0.kind == .onList }, theme)
                    section("Yours, left as they are", result.entries.filter { $0.kind == .keepEdited }, theme)
                    let notes = notes(result)
                    if !notes.isEmpty { VStack(alignment: .leading, spacing: 6) { ForEach(notes, id: \.self) { PageNote($0) } } }
                } else if loaded {
                    PageNote("That's too many meals for one list. Choose a shorter week.")
                } else {
                    ProgressView().frame(maxWidth: .infinity).accessibilityLabel("Working out the list")
                }
            }
            .accessibilityIdentifier("shopping-sheet")
            .navigationTitle(plan == nil ? "Add to Grocery List" : "Shopping List")
            .inlineTitle()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("shopping-cancel")
                }
            }
            .pageFoot {
                PageButton(title: buttonTitle(chosen), isPrimary: true) { apply(chosen) }
                    .disabled(chosen.isEmpty || working)
                    .accessibilityIdentifier("shopping-apply")
            }
        }
        .tint(theme.accent)
        .appStyled()
        .task { await load() }
        .onChange(of: targetID) { flipped = [] }
    }

    private func buttonTitle(_ chosen: [MealShopping.Entry]) -> String {
        let name = target?.name ?? newListName
        guard !chosen.isEmpty else { return "Add to \(name)" }
        return chosen.allSatisfy { $0.kind == .add } ? "Add \(chosen.count) to \(name)" : "Update \(name) (\(chosen.count))"
    }

    private func load() async {
        guard !loaded else { return }
        switch source {
        case .recipe(let document, let name, let servings):
            targetID = lists.first { $0.listType == .grocery }?.id
            meals = [MealShopping.Meal(id: "recipe", date: MealWeek.day(.now), slot: .dinner, document: document, servings: servings)]
            names = ["recipe": name]
            dietary = ["recipe": document.dietary]
        case .plan(let plan, let days):
            guard let planner else { return }
            // Meals not yet eaten in the week shown.
            let week = planner.meals.filter { days.contains($0.meal.date) && !$0.item.isChecked }
            let found = await planner.recipes(for: week)
            meals = found.meals
            for meal in week {
                let id = meal.item.id.uuidString.lowercased()
                names[id] = planner.title(meal)
                dietary[id] = found.notes[meal.id]
            }
            leftOut = found.left.map(planner.title)
            await engine.projectLinks.refresh(plan.id)
            targetID = planner.shoppingLists(among: lists).first?.id
        }
        let names = meals.flatMap { $0.document.ingredients.map(\.name) }
        let home = AtHome.page(in: modelContext)
        enough = AtHome.enough(names, page: home, today: MealWeek.day(.now))
        atHome = KitchenFacts(context: modelContext).atHome(names)
        pantry = Pantry.have(names, entries: home.noted, today: MealWeek.day(.now))
        loaded = true
    }

    private func key(_ entry: MealShopping.Entry) -> String { "\(entry.kind.rawValue)|\(entry.itemID ?? "")|\(entry.key)" }

    /// Something to add that they likely have enough of.
    private func isAtHome(_ entry: MealShopping.Entry) -> Bool { entry.kind == .add && enough[Kitchen.key(entry.name)] != nil }

    private func canTick(_ entry: MealShopping.Entry) -> Bool { [.add, .change, .remove].contains(entry.kind) }

    private func isTicked(_ entry: MealShopping.Entry) -> Bool {
        guard canTick(entry) else { return false }
        // Taking away, adding back what someone removed, and buying what is likely at home wait to be asked for.
        let starts = entry.kind != .remove && !entry.removedBefore && !isAtHome(entry)
        return starts != flipped.contains(key(entry))
    }

    @ViewBuilder
    private func section(_ title: String, _ entries: [MealShopping.Entry], _ theme: Theme, note: String? = nil) -> some View {
        if !entries.isEmpty {
            PageSection(title, note: note) { ForEach(entries, id: \.self) { row($0, theme) } }
        }
    }

    private func detail(_ entry: MealShopping.Entry) -> String {
        var parts: [String] = []
        let needed = RecipeLineText.amount(entry.amount, unit: entry.unit, pack: entry.pack)
        let was = RecipeLineText.amount(entry.was, unit: entry.wasUnit, pack: nil)
        switch entry.kind {
        case .add, .onList: break   // Said with the name.
        case .change: parts.append("\(was ?? "no amount") → \(needed ?? "no amount")")
        case .keepEdited: parts.append("Meals need \(needed ?? "some")")
        case .remove: parts.append("No meal needs it now")
        }
        if entry.optional { parts.append("optional") }
        if entry.approximate { parts.append("cups and spoons assumed") }
        if entry.removedBefore { parts.append("you took it off before") }
        // What they noted themselves says more than what was once bought.
        if isAtHome(entry), let why = enough[Kitchen.key(entry.name)] {
            parts.append(why)
        } else if entry.kind == .add || entry.kind == .change, let noted = pantry[Kitchen.key(entry.name)] {
            parts.append(Pantry.mayHave(noted, today: MealWeek.day(.now)))
        } else if entry.kind == .add, let hint = atHome[Kitchen.key(entry.name)] {
            parts.append(hint.text)
        }
        if plan != nil {
            let meals = entry.meals.compactMap { names[$0] }
            if !meals.isEmpty { parts.append("for \(Array(Set(meals)).sorted().joined(separator: ", "))") }
        }
        return parts.joined(separator: " · ")
    }

    private func row(_ entry: MealShopping.Entry, _ theme: Theme) -> some View {
        let ticked = isTicked(entry)
        let detail = detail(entry)
        let needed = entry.kind == .add || entry.kind == .onList ? RecipeLineText.amount(entry.amount, unit: entry.unit, pack: entry.pack) : nil
        let waits = isAtHome(entry) && !ticked
        return Button {
            if canTick(entry), flipped.remove(key(entry)) == nil { flipped.insert(key(entry)) }
        } label: {
            PageRow(title: [needed, entry.name].compactMap { $0 }.joined(separator: " "), detail: detail.isEmpty ? nil : detail, isQuiet: waits) {
                if canTick(entry) { PageTick(isOn: ticked) }
            } trailing: {
                if waits { PageTag("Add") }
            }
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(ticked ? .isSelected : [])
        .accessibilityIdentifier("shopping-row-\(entry.name)")
    }

    /// What the lines don't say: meals left out, amounts used as written, and what's known about diet.
    private func notes(_ result: MealShopping.Result) -> [String] {
        var notes: [String] = []
        if !leftOut.isEmpty { notes.append("Not included, as there's no recipe you can open: \(leftOut.joined(separator: ", ")).") }
        let unscaled = result.unscaled.compactMap { names[$0] }
        if !unscaled.isEmpty { notes.append("Used as written, as servings couldn't be worked out: \(unscaled.joined(separator: ", ")).") }
        var unknown: [String] = []
        for meal in meals {
            let name = names[meal.id] ?? "Recipe"
            let stated = dietary[meal.id] ?? []
            if stated.isEmpty { if !unknown.contains(name) { unknown.append(name) } }
            for note in stated {
                let line = "\(name): \(note.text)"
                if !notes.contains(line) { notes.append(line) }
            }
        }
        if !unknown.isEmpty { notes.append("Dietary and allergen information is unknown for: \(unknown.joined(separator: ", ")).") }
        return notes
    }

    private func apply(_ entries: [MealShopping.Entry]) {
        guard !working else { return }
        working = true
        errorText = nil
        Task {
            defer { working = false }
            let list = target ?? ClearList.newGroceryList(named: newListName, in: modelContext)
            var link: UUID?
            if let planner {
                do { link = try await engine.projectLinks.link(shoppingList: list, to: planner.plan) } catch {
                    errorText = "Nothing was added. \(error.localizedDescription)"
                    if target == nil { modelContext.delete(list); try? modelContext.save() }
                    return
                }
            }
            var name: String?
            if case .recipe(_, let recipeName, _) = source { name = recipeName }
            MealShoppingList(context: modelContext).apply(entries, to: list, link: link, recipeName: name)
            dismiss()
        }
    }
}
