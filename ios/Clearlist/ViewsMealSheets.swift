//
//  ViewsMealSheets.swift
//  Clearlist
//
//  Adding or replacing a meal, and one meal's details (ClearList V2 Phase 6). On a shared plan a person's recipe stays
//  private until they choose what its members may read; until then they see "Private recipe". Words are OWNER REVIEW.
//
//  Identifiers: `meal-add-sheet`, `meal-pick-<recipe>`, `meal-name`, `meal-plan-picker`, `meal-day`,
//  `meal-slot`, `meal-servings`, `meal-add-save`, `meal-add-cancel`, `meal-sheet`, `meal-cook`, `meal-open-recipe`,
//  `meal-share`, `meal-replace`, `meal-repeat`, `meal-remove`, `meal-save`, `meal-repeat-save`.
//

import SwiftData
import SwiftUI

extension MealShopping.Slot {
    // OWNER REVIEW.
    var title: String {
        switch self {
        case .breakfast: "Breakfast"
        case .lunch: "Lunch"
        case .dinner: "Dinner"
        case .snack: "Snack"
        case .other: "Other"
        }
    }
}

/// "Monday 22 December".
func mealDayTitle(_ day: String) -> String {
    MealWeek.date(day)?.formatted(.dateTime.weekday(.wide).day().month(.wide)) ?? day
}

/// Servings on a meal: none means as the recipe is written.
private struct MealServingsStepper: View {
    @Binding var servings: Int

    var body: some View {
        PageField("Servings") {
            PageStepper(text: servings == 0 ? "As written" : "Serves \(servings)", identifier: "meal-servings", value: $servings,
                        range: 0...Int(RecipeMath.maxServings))
        }
    }
}

/// Breakfast, lunch, dinner, snack or other.
private struct MealSlotChips: View {
    @Binding var slot: MealShopping.Slot

    var body: some View {
        PageChips(choices: Array(MealShopping.Slot.allCases), title: \.title, identifier: { "meal-slot-\($0.id)" }, chosen: $slot)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("meal-slot")
    }
}

struct AddMealSheet: View {
    /// Nil asks which plan.
    var plan: ClearList? = nil
    /// Set when adding a recipe from its own page.
    var recipe: Recipe? = nil
    var servings: Int? = nil
    var day: String? = nil
    /// The meal whose recipe or name is being changed; its day, time, servings and cook stay.
    var replacing: ListItem? = nil

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Query private var allLists: [ClearList]
    @Query(sort: \Recipe.name) private var stored: [Recipe]
    /// Favourites first.
    private var recipes: [Recipe] {
        let mine = stored.filter(\.isVisibleToCurrentAccount)
        return mine.filter(\.isFavourite) + mine.filter { !$0.isFavourite }
    }

    @State private var name = ""
    @State private var search = ""
    @State private var planID: UUID?
    @State private var date = Date()
    @State private var slot = MealShopping.Slot.dinner
    @State private var count = 0
    @State private var loaded = false
    @State private var working = false
    @State private var errorText: String?
    /// The recipe just planned on a shared plan, waiting for its author to say what members may read.
    @State private var asking: (recipe: Recipe, link: UUID, plan: ClearList)?

    private var plans: [ClearList] {
        ClearList.inHomeOrder(allLists.filter {
            ListViewSafety.isAvailable($0, in: modelContext) && $0.isProject && $0.projectKind == .mealPlan && !$0.isArchived
                && $0.isVisibleToCurrentAccount && !$0.isSharedViewer
        })
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            PageScroll {
                if let errorText { PageNote(errorText, isWarning: true) }
                if let recipe {
                    PageTitle(recipe.name)
                    PageCard {
                        planPicker
                        dayPicker
                        MealServingsStepper(servings: $count)
                    }
                    MealSlotChips(slot: $slot)
                } else {
                    if replacing == nil {
                        if let day { PageTitle(mealDayTitle(day)) } else { PageCard { planPicker; dayPicker } }
                        MealSlotChips(slot: $slot)
                    }
                    pick(theme)
                }
            }
            .accessibilityIdentifier("meal-add-sheet")   // before the foot, whose button would take its name
            .environment(\.pageHex, recipe.map { RecipeHue.hex($0.name) })
            .pageFoot(isShown: recipe != nil) {
                PageButton(title: "Add to Meal Plan", isPrimary: true) { save(recipe) }
                    .disabled(working)
                    .accessibilityIdentifier("meal-add-save")
            }
            .navigationTitle(replacing == nil ? "Add Meal" : "Replace Meal")
            .inlineTitle()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("meal-add-cancel")
                }
            }
            .modifier(ShareRecipeQuestion(isOn: Binding(get: { asking != nil }, set: { if !$0 { asking = nil; dismiss() } })) { share in
                guard let asking else { return }
                Task {
                    do {
                        try await MealPlanner(plan: asking.plan, context: modelContext).share(share, recipe: asking.recipe, link: asking.link)
                    } catch {}   // The meal is planned and the recipe stays private; the meal's page offers it again.
                    self.asking = nil
                    dismiss()
                }
            })
        }
        .tint(theme.accent)
        .appStyled()
        .onAppear(perform: load)
    }

    private func load() {
        guard !loaded else { return }
        loaded = true
        planID = plan?.id ?? plans.first?.id
        count = servings ?? 0
        if let day, let start = MealWeek.date(day) { date = start }
    }

    @ViewBuilder private var planPicker: some View {
        if plan == nil, plans.count > 1 {
            PageField("Plan") {
                Picker("Plan", selection: $planID) { ForEach(plans, id: \.id) { Text($0.name).tag(UUID?.some($0.id)) } }
                    .labelsHidden()
                    .accessibilityIdentifier("meal-plan-picker")
            }
        }
    }

    private var dayPicker: some View {
        PageField("Day") {
            DatePicker("Day", selection: $date, displayedComponents: .date).labelsHidden().accessibilityIdentifier("meal-day")
        }
    }

    /// A tap on a recipe is all it takes.
    @ViewBuilder private func pick(_ theme: Theme) -> some View {
        let recipes = recipes
        let shown = search.isEmpty ? recipes
            : recipes.filter { RecipeSearch.matches(search, title: $0.name, ingredients: $0.ingredientLines, tags: $0.tags) }
        if !recipes.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                StyleSectionTitle(title: "Your recipes", hasRule: false)
                if recipes.count > 6 {
                    PageCard {
                        TextField("Search recipes", text: $search).appFont(size: theme.bodySize).frame(minHeight: 48).accessibilityIdentifier("meal-search")
                    }
                }
                if shown.isEmpty { PageNote("Nothing matches.") }
                PageRows(items: shown, hex: { RecipeHue.hex($0.name) }) { recipe in
                    Button { save(recipe) } label: {
                        PageRow(title: recipe.name, detail: recipe.tags.isEmpty ? nil : recipe.tags.joined(separator: " · ")) {
                            if theme.style != .ledger { ColorMarker(hex: RecipeHue.hex(recipe.name), symbol: "fork.knife", size: 32) }
                        } trailing: {
                            if recipe.isFavourite {
                                Image(systemName: "heart.fill").appFont(size: 13).foregroundStyle(theme.accent).accessibilityLabel("Favourite")
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .disabled(working)
                    .accessibilityIdentifier("meal-pick-\(recipe.name)")
                }
            }
        }
        PageSection("Something else") {
            HStack(spacing: 8) {
                TextField("e.g. Leftovers", text: $name)
                    .appFont(size: theme.bodySize)
                    .submitLabel(.done)
                    .onSubmit { if !isNameless { save(nil) } }
                    .accessibilityLabel("Meal name")
                    .accessibilityIdentifier("meal-name")
                Button { save(nil) } label: { PageTag(replacing == nil ? "Add" : "Replace").frame(minHeight: 44).contentShape(Rectangle()) }
                    .buttonStyle(.plain)
                    .opacity(isNameless ? 0.4 : 1)
                    .disabled(isNameless || working)
                    .accessibilityIdentifier("meal-name-save")
            }
            .frame(minHeight: theme.rowHeight)
        }
    }

    private var isNameless: Bool { name.trimmingCharacters(in: .whitespaces).isEmpty }

    /// `picked` nil: the name typed.
    private func save(_ picked: Recipe?) {
        guard !working else { return }
        working = true
        errorText = nil
        let target = plan ?? allLists.first { $0.id == planID }
            ?? ProjectEdits.create(name: "Meal plan", type: .mealPlan, date: nil, budget: nil, in: modelContext)
        let planner = MealPlanner(plan: target, context: modelContext)
        Task {
            defer { working = false }
            do {
                if let replacing {
                    try await replace(replacing, with: picked, planner: planner)
                } else if let picked {
                    let made = try await planner.plan(picked, date: MealWeek.day(date), slot: slot, servings: count == 0 ? nil : count)
                    if made.asks { asking = (picked, made.link, target); return }
                } else {
                    let meal = PlannedMeal(date: MealWeek.day(date), slot: slot, servings: count == 0 ? nil : count)
                    guard planner.add(meal, named: name) != nil else { throw ProjectError(refusal: .readOnly) }
                }
                dismiss()
            } catch { errorText = error.localizedDescription }
        }
    }

    private func replace(_ item: ListItem, with picked: Recipe?, planner: MealPlanner) async throws {
        guard ListViewSafety.isAvailable(item, in: modelContext), var meal = item.meal else { return }
        guard let picked else {
            meal.link = nil
            planner.change(item, to: meal, name: name.trimmingCharacters(in: .whitespaces))
            return
        }
        let store = SharedListSyncEngine.shared.projectLinks
        let link = try await store.link(recipe: picked, to: planner.plan)
        meal.link = link.uuidString.lowercased()
        let onServer = store.isShared(planner.plan) && !planner.plan.localProjectLinks.contains { $0.id == link }
        let share = store.recipes.linked[planner.plan.id]?.first { $0.linkID == link }?.share ?? RecipeWire.Share.none
        planner.change(item, to: meal, name: onServer && share == .none ? MealPlanner.privateName : picked.name)
    }
}

/// What a shared plan's members may read of a recipe just planned. Keeping it private needs no choice.
struct ShareRecipeQuestion: ViewModifier {
    @Binding var isOn: Bool
    let choose: (RecipeWire.Share) -> Void

    func body(content: Content) -> some View {
        content.confirmationDialog("What can people on this plan see?", isPresented: $isOn, titleVisibility: .visible) {
            Button("Keep It Private") { choose(.none) }
            Button("Share the Recipe") { choose(.recipe) }
            Button("Share With My Dietary Notes") { choose(.withDietary) }
        } message: {
            Text("Private: others see \u{201C}Private recipe\u{201D}. You can change this later from the meal.")
        }
    }
}

struct MealSheet: View {
    let plan: ClearList
    let item: ListItem
    let people: [AssignablePerson]
    /// The week the plan page shows, for repeating.
    let days: [String]

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared

    @State private var date = Date()
    @State private var slot = MealShopping.Slot.dinner
    @State private var count = 0
    @State private var cook: String?
    @State private var loaded = false
    @State private var showReplace = false
    @State private var showRepeat = false
    @State private var confirmRemove = false
    @State private var errorText: String?

    private var planner: MealPlanner { MealPlanner(plan: plan, context: modelContext) }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            if ListViewSafety.isAvailable(item, in: modelContext), let meal = item.meal {
                content(MealPlanner.Meal(item: item, meal: meal), theme)
            } else {
                ContentUnavailableView("Meal Not Available", systemImage: "fork.knife", description: Text("It was removed."))
                    .toolbar { ToolbarItem(placement: .cancellationAction) { BarButton("Close", systemImage: "xmark") { dismiss() } } }
            }
        }
        .tint(theme.accent)
        .appStyled()
        .onAppear(perform: load)
    }

    private func load() {
        guard !loaded, let meal = item.meal else { return }
        loaded = true
        date = MealWeek.date(meal.date) ?? Date()
        slot = meal.slot
        count = meal.servings ?? 0
        cook = item.assigneeKey
    }

    private func content(_ meal: MealPlanner.Meal, _ theme: Theme) -> some View {
        let source = planner.source(meal.meal)
        let canEdit = planner.canEdit
        return PageScroll {
            if let errorText { PageNote(errorText, isWarning: true) }
            PageTitle(planner.title(meal))
            recipeCard(source, meal: meal)
            Group {
                MealSlotChips(slot: $slot)
                PageCard {
                    PageField("Day") {
                        DatePicker("Day", selection: $date, displayedComponents: .date).labelsHidden().accessibilityIdentifier("meal-day")
                    }
                    MealServingsStepper(servings: $count)
                    if !people.isEmpty {
                        PageField("Who cooks") {
                            Picker("Who cooks", selection: $cook) {
                                Text("Nobody").tag(String?.none)
                                ForEach(people) { Text($0.displayName).tag(String?.some($0.id)) }
                            }
                            .labelsHidden()
                            .accessibilityIdentifier("meal-cook")
                        }
                    }
                }
            }
            .disabled(!canEdit)
            if canEdit {
                PageCard {
                    PageAction("Replace", symbol: "arrow.triangle.2.circlepath") { showReplace = true }.accessibilityIdentifier("meal-replace")
                    PageAction("Repeat on Other Days", symbol: "repeat") { showRepeat = true }.accessibilityIdentifier("meal-repeat")
                    PageAction("Remove", symbol: "trash", role: .destructive) { confirmRemove = true }.accessibilityIdentifier("meal-remove")
                }
            }
        }
        .environment(\.pageHex, meal.meal.link == nil ? nil : RecipeHue.hex(planner.title(meal)))
        .accessibilityIdentifier("meal-sheet")
        .navigationTitle("Meal")
        .inlineTitle()
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
            if canEdit {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") { save(meal) }.accessibilityIdentifier("meal-save")
                }
            }
        }
        .sheet(isPresented: $showReplace) { AddMealSheet(plan: plan, replacing: item) }
        .sheet(isPresented: $showRepeat) { RepeatMealSheet(plan: plan, meal: meal, days: days) }
        .confirmationDialog("Remove this meal?", isPresented: $confirmRemove, titleVisibility: .visible) {
            Button("Remove Meal", role: .destructive) { planner.remove(item); dismiss() }
            Button("Cancel", role: .cancel) {}
        }
    }

    @ViewBuilder
    private func recipeCard(_ source: MealPlanner.Source, meal: MealPlanner.Meal) -> some View {
        switch source {
        case .none:
            EmptyView()
        case .unavailable:
            PageNote("Its recipe is private, or no longer there.")
        case .mine(let recipe):
            PageCard {
                link(RecipePage(subject: .mine(recipe), initialServings: meal.meal.servings))
                if let share = planner.share(of: meal.meal), let link = meal.meal.link.flatMap(UUID.init(uuidString:)) {
                    PageField("Others can see") {
                        Picker("Others can see", selection: Binding(get: { share }, set: { change(share: $0, recipe: recipe, link: link) })) {
                            ForEach(RecipeWire.Share.allCases) { Text($0.title).tag($0) }
                        }
                        .labelsHidden()
                        .accessibilityIdentifier("meal-share")
                    }
                }
            }
        case .shared(let id, let name):
            PageCard { link(RecipePage(subject: .shared(recipeID: id, name: name), initialServings: meal.meal.servings)) }
        }
    }

    private func link(_ page: RecipePage) -> some View {
        NavigationLink { Pushed { page } } label: {
            HStack {
                PageActionLabel(title: "Open Recipe", symbol: "book")
                PageChevron()
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("meal-open-recipe")
    }

    private func change(share: RecipeWire.Share, recipe: Recipe, link: UUID) {
        errorText = nil
        Task {
            do { try await planner.share(share, recipe: recipe, link: link) } catch { errorText = error.localizedDescription }
        }
    }

    private func save(_ meal: MealPlanner.Meal) {
        var changed = meal.meal
        changed.date = MealWeek.day(date)
        changed.slot = slot
        changed.servings = count == 0 ? nil : count
        planner.change(item, to: changed)
        planner.assign(item, to: people.first { $0.id == cook })
        dismiss()
    }
}

private struct RepeatMealSheet: View {
    let plan: ClearList
    let meal: MealPlanner.Meal
    let days: [String]

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @State private var chosen: Set<String> = []

    /// This week and the next, less the meal's own day.
    private var choices: [String] {
        let next = days.compactMap { MealWeek.date($0).flatMap { Calendar.current.date(byAdding: .day, value: 7, to: $0) } }
        return (days + next.map { MealWeek.day($0) }).filter { $0 != meal.meal.date }
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            PageScroll {
                PageCard {
                    ForEach(choices, id: \.self) { day in
                        Button { if chosen.remove(day) == nil { chosen.insert(day) } } label: {
                            PageRow(title: mealDayTitle(day)) { PageTick(isOn: chosen.contains(day)) } trailing: {}
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(chosen.contains(day) ? .isSelected : [])
                    }
                }
            }
            .navigationTitle("Repeat")
            .inlineTitle()
            .sheetButtons("Add", disabled: chosen.isEmpty, confirmID: "meal-repeat-save", cancel: { dismiss() }) {
                MealPlanner(plan: plan, context: modelContext).repeat(meal, on: chosen.sorted())
                dismiss()
            }
        }
        .tint(theme.accent)
        .appStyled()
    }
}
