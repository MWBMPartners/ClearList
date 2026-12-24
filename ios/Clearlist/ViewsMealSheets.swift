//
//  ViewsMealSheets.swift
//  Clearlist
//
//  Adding or replacing a meal, and one meal's details (ClearList V2 Phase 6). On a shared plan a person's recipe stays
//  private until they choose what its members may read; until then they see "Private recipe". Words are OWNER REVIEW.
//
//  Identifiers: `meal-add-sheet`, `meal-source`, `meal-pick-<recipe>`, `meal-name`, `meal-plan-picker`, `meal-day`,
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
        Stepper(value: $servings, in: 0...Int(RecipeMath.maxServings)) {
            Text(servings == 0 ? "Servings: as written" : "Servings: \(servings)").appFont(size: 16)
        }
        .styledStepper()
        .frame(minHeight: 44)
        .accessibilityIdentifier("meal-servings")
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
    private var recipes: [Recipe] { stored.filter(\.isVisibleToCurrentAccount) }

    private enum From: String, CaseIterable, Identifiable {
        case recipes = "Recipes", favourites = "Favourites", name = "By Name"
        var id: String { rawValue }
    }

    @State private var from = From.recipes
    @State private var chosen: UUID?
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

    private var pickedRecipe: Recipe? {
        recipe ?? (from == .name ? nil : recipes.first { $0.id == chosen })
    }

    private var canSave: Bool {
        !working && (recipe != nil || (from == .name ? !name.trimmingCharacters(in: .whitespaces).isEmpty : pickedRecipe != nil))
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            List {
                if let errorText {
                    Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
                }
                if recipe == nil { pickSection(theme) }
                if replacing == nil { whenSection }
            }
            .styledList()
            .accessibilityIdentifier("meal-add-sheet")
            .navigationTitle(replacing == nil ? "Add Meal" : "Replace Meal")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("meal-add-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton(replacing == nil ? "Add" : "Replace", systemImage: "checkmark") { save() }
                        .disabled(!canSave)
                        .accessibilityIdentifier("meal-add-save")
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
        if recipes.isEmpty { from = .name }
    }

    @ViewBuilder
    private func pickSection(_ theme: Theme) -> some View {
        Section {
            Picker("Add from", selection: $from) {
                ForEach(From.allCases) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("meal-source")
            if from == .name {
                TextField("Meal name, e.g. Leftovers", text: $name)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("meal-name")
            } else {
                let shown = recipes.filter {
                    (from != .favourites || $0.isFavourite)
                        && (search.isEmpty || RecipeSearch.matches(search, title: $0.name, ingredients: $0.ingredientLines, tags: $0.tags))
                }
                TextField("Search recipes", text: $search).frame(minHeight: 44)
                if shown.isEmpty {
                    Text(from == .favourites ? "No favourites yet." : "No recipes here.")
                        .foregroundStyle(theme.textSecondary).frame(minHeight: 44)
                }
                ForEach(shown, id: \.persistentModelID) { item in
                    Button { chosen = item.id } label: {
                        HStack {
                            Text(item.name).appFont(size: 16).foregroundStyle(theme.text)
                            Spacer(minLength: 8)
                            if chosen == item.id { Image(systemName: "checkmark").foregroundStyle(theme.accent).accessibilityHidden(true) }
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(chosen == item.id ? .isSelected : [])
                    .accessibilityIdentifier("meal-pick-\(item.name)")
                }
            }
        }
        .styledRow()
    }

    private var whenSection: some View {
        Section {
            if plan == nil {
                Picker("Plan", selection: $planID) {
                    if plans.isEmpty { Text("New meal plan").tag(UUID?.none) }
                    ForEach(plans, id: \.id) { Text($0.name).tag(UUID?.some($0.id)) }
                }
                .frame(minHeight: 44)
                .accessibilityIdentifier("meal-plan-picker")
            }
            DatePicker("Day", selection: $date, displayedComponents: .date)
                .frame(minHeight: 44)
                .accessibilityIdentifier("meal-day")
            Picker("Meal", selection: $slot) {
                ForEach(MealShopping.Slot.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .frame(minHeight: 44)
            .accessibilityIdentifier("meal-slot")
            MealServingsStepper(servings: $count)
        }
        .styledRow()
    }

    private func save() {
        guard canSave else { return }
        working = true
        errorText = nil
        let target = plan ?? allLists.first { $0.id == planID }
            ?? ProjectEdits.create(name: "Meal plan", type: .mealPlan, date: nil, budget: nil, in: modelContext)
        let planner = MealPlanner(plan: target, context: modelContext)
        let picked = pickedRecipe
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
        return List {
            if let errorText {
                Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
            }
            Section {
                Text(planner.title(meal)).appFont(size: 20, weight: .semibold).foregroundStyle(theme.text)
                    .accessibilityAddTraits(.isHeader)
                recipeRow(source, meal: meal, theme)
                if case .mine(let recipe) = source, let share = planner.share(of: meal.meal), let link = meal.meal.link.flatMap(UUID.init(uuidString:)) {
                    Picker("Others can see", selection: Binding(get: { share }, set: { change(share: $0, recipe: recipe, link: link) })) {
                        ForEach(RecipeWire.Share.allCases) { Text($0.title).tag($0) }
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("meal-share")
                }
            }
            .styledRow()
            Section {
                DatePicker("Day", selection: $date, displayedComponents: .date)
                    .frame(minHeight: 44).accessibilityIdentifier("meal-day")
                Picker("Meal", selection: $slot) {
                    ForEach(MealShopping.Slot.allCases, id: \.self) { Text($0.title).tag($0) }
                }
                .frame(minHeight: 44).accessibilityIdentifier("meal-slot")
                MealServingsStepper(servings: $count)
                if !people.isEmpty {
                    Picker("Who cooks", selection: $cook) {
                        Text("Nobody").tag(String?.none)
                        ForEach(people) { Text($0.displayName).tag(String?.some($0.id)) }
                    }
                    .frame(minHeight: 44).accessibilityIdentifier("meal-cook")
                }
            }
            .disabled(!canEdit)
            .styledRow()
            if canEdit {
                Section {
                    Button { showReplace = true } label: { Label("Replace…", systemImage: "arrow.triangle.2.circlepath") }
                        .frame(minHeight: 44).accessibilityIdentifier("meal-replace")
                    Button { showRepeat = true } label: { Label("Repeat on Other Days…", systemImage: "repeat") }
                        .frame(minHeight: 44).accessibilityIdentifier("meal-repeat")
                    Button(role: .destructive) { confirmRemove = true } label: { Label("Remove", systemImage: "trash") }
                        .frame(minHeight: 44).accessibilityIdentifier("meal-remove")
                }
                .styledRow()
            }
        }
        .styledList()
        .accessibilityIdentifier("meal-sheet")
        .navigationTitle("Meal")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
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
    private func recipeRow(_ source: MealPlanner.Source, meal: MealPlanner.Meal, _ theme: Theme) -> some View {
        switch source {
        case .none:
            EmptyView()
        case .unavailable:
            Text("Its recipe is private, or no longer there.").appFont(size: 14).foregroundStyle(theme.textSecondary).frame(minHeight: 44)
        case .mine(let recipe):
            link(RecipePage(subject: .mine(recipe), initialServings: meal.meal.servings))
        case .shared(let id, let name):
            link(RecipePage(subject: .shared(recipeID: id, name: name), initialServings: meal.meal.servings))
        }
    }

    private func link(_ page: RecipePage) -> some View {
        NavigationLink { Pushed { page } } label: { Label("Open Recipe", systemImage: "book") }
            .frame(minHeight: 44)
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
            List {
                Section {
                    ForEach(choices, id: \.self) { day in
                        Button {
                            if chosen.remove(day) == nil { chosen.insert(day) }
                        } label: {
                            HStack {
                                Text(mealDayTitle(day)).appFont(size: 16).foregroundStyle(theme.text)
                                Spacer(minLength: 8)
                                if chosen.contains(day) { Image(systemName: "checkmark").foregroundStyle(theme.accent).accessibilityHidden(true) }
                            }
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(chosen.contains(day) ? .isSelected : [])
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Repeat")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Add", systemImage: "checkmark") {
                        MealPlanner(plan: plan, context: modelContext).repeat(meal, on: chosen.sorted())
                        dismiss()
                    }
                    .disabled(chosen.isEmpty)
                    .accessibilityIdentifier("meal-repeat-save")
                }
            }
        }
        .tint(theme.accent)
        .appStyled()
    }
}
