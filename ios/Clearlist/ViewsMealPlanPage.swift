//
//  ViewsMealPlanPage.swift
//  Clearlist
//
//  A week's meal plan (ClearList V2 Phase 6): a project of type meal_plan, its meals by day and time of day, and its
//  shopping list. Everything else a project does is one tap away under More. Words are OWNER REVIEW.
//
//  Identifiers: `meal-plan-page`, `plan-week`, `plan-previous`, `plan-next`, `plan-today`, `plan-add-<yyyy-MM-dd>`,
//  `plan-meal-<name>`, `plan-meal-menu-<name>`, `plan-shopping`, `plan-shopping-list-<name>`, `plan-more`,
//  `plan-details`, `plan-open-list`, `plan-share`, `plan-edit`.
//

import SwiftData
import SwiftUI

struct MealPlanPage: View {
    let plan: ClearList
    var onOpen: (ClearList) -> Void = { _ in }

    @Environment(\.modelContext) private var modelContext
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query private var allLists: [ClearList]
    @Query private var recipes: [Recipe]
    @Query(sort: \HouseholdMember.name) private var household: [HouseholdMember]

    @State private var shown = Date()
    @State private var subscribed = false
    @State private var adding: Day?
    @State private var editing: ListItem?
    @State private var removing: ListItem?
    @State private var showShopping = false
    @State private var showEdit = false
    @State private var showShare = false
    @State private var showDetails = false
    @State private var showAsList = false
    @State private var opened: ClearList?
    @State private var cooking: CookingRequest?
    @State private var openingCooking = false
    @State private var cookingError: String?
    @State private var estimate: Kitchen.Estimate?
    @State private var reuse: [Kitchen.Reuse] = []
    @State private var reused: Recipe?

    private struct Day: Identifiable { let id: String }

    private var store: ProjectLinkStore { engine.projectLinks }
    private var planner: MealPlanner { MealPlanner(plan: plan, context: modelContext) }

    private var people: [AssignablePerson] {
        ListAssignments.people(for: plan, members: engine.members(of: plan.id), household: household,
                               myUserID: SupabaseManager.shared.currentUserId, myName: SupabaseManager.shared.cachedDisplayName)
    }

    var body: some View {
        let theme = Theme.current
        let planner = planner
        let people = people
        let days = MealWeek.days(containing: shown)
        let meals = planner.meals.filter { days.contains($0.meal.date) }
        List {
            weekSection(days, theme)
            cookingSection(planner, theme)
            ForEach(days, id: \.self) { day in
                daySection(day, meals.filter { $0.meal.date == day }, people, planner, theme)
            }
            shoppingSection(meals, planner, theme)
            KitchenEstimateSection(estimate: estimate)
            KitchenReuseSection(reuse: reuse) { id in
                reused = UUID(uuidString: id).flatMap { Recipe.find($0, in: modelContext) }
            }
        }
        .stage { $0
            .styledList()
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
            .styledCanvas()
            .accessibilityIdentifier("meal-plan-page")
            .navigationTitle("\(plan.emoji) \(plan.name)")
        }
        .stage { $0
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { ToolbarItem(placement: .primaryAction) { moreMenu } }
            .sheet(item: $adding) { AddMealSheet(plan: plan, day: $0.id) }
            .sheet(item: $editing) { MealSheet(plan: plan, item: $0, people: people, days: days) }
            .sheet(isPresented: $showShopping) { ShoppingSheet(plan: plan, days: days) }
            .cookingCover($cooking)
        }
        .stage { $0
            .sheet(isPresented: $showEdit) { ProjectSheet(project: plan) }
            .sheet(isPresented: $showShare) { ShareEntrySheet(list: plan) }
            .navigationDestination(isPresented: $showDetails) { ProjectPage(project: plan, onOpen: onOpen) }
            .navigationDestination(isPresented: $showAsList) { ListDetailView(list: plan) }
            .navigationDestination(item: $opened) { ListDestination(list: $0, onOpen: onOpen) }
            .navigationDestination(item: $reused) { RecipePage(subject: .mine($0)) }
        }
        .stage { $0
            .task(id: meals.map { "\($0.id)|\($0.meal.link ?? "")|\($0.item.isChecked)" }) { await readKitchen(meals) }
            .confirmationDialog("Remove this meal?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                                titleVisibility: .visible) {
                Button("Remove Meal", role: .destructive) {
                    if let removing { planner.remove(removing) }
                    removing = nil
                }
                Button("Cancel", role: .cancel) { removing = nil }
            }
            .task(id: plan.isSharedRemotely) {
                guard store.isShared(plan) else { return }
                await store.uploadPending(plan)
                await store.refresh(plan.id)
                await store.recipes.refresh(plan.id)
            }
            .onAppear {
                if plan.isSharedRemotely, plan.shareRole != "revoked", !subscribed { engine.subscribe(to: plan); subscribed = true }
            }
            .onDisappear { if subscribed { engine.unsubscribe(from: plan.id); subscribed = false } }
        }
    }

    /// The week's estimate and what else would use up what was bought. Eaten meals cost nothing more.
    private func readKitchen(_ meals: [MealPlanner.Meal]) async {
        let planner = planner
        let found = await planner.recipes(for: meals.filter { !$0.item.isChecked }).meals
        let facts = KitchenFacts(context: modelContext)
        let names = found.flatMap { $0.document.ingredients.filter { !$0.optional }.map(\.name) }
        estimate = facts.estimate(names)
        let planned = Set(meals.compactMap { meal -> UUID? in
            if case .mine(let recipe) = planner.source(meal.meal) { return recipe.id }
            return nil
        })
        reuse = facts.reuse(found.flatMap { $0.document.ingredients.map(\.name) },
                            candidates: KitchenFacts.savedDishes(in: modelContext, planned: planned),
                            excluding: Set(planned.map { $0.uuidString.lowercased() }))
    }

    /// Today's meals that can be cooked, a button for each time of day: its dishes are cooked to be ready together. Words
    /// are OWNER REVIEW.
    @ViewBuilder private func cookingSection(_ planner: MealPlanner, _ theme: Theme) -> some View {
        let today = planner.meals.filter { $0.meal.date == MealWeek.day(.now) && !$0.item.isChecked && canCook($0, planner) }
        let slots = MealShopping.Slot.allCases.filter { slot in today.contains { $0.meal.slot == slot } }
        if !slots.isEmpty {
            Section {
                ForEach(slots, id: \.self) { slot in
                    Button { cook(today.filter { $0.meal.slot == slot }, planner) } label: {
                        Label(slot == .other ? "Cook Today's Meal" : "Cook Today's \(slot.title)", systemImage: "frying.pan")
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .foregroundStyle(theme.accent)
                    .disabled(openingCooking)
                    .accessibilityIdentifier("plan-cook-\(slot.id)")
                }
            } footer: {
                Group {
                    if let cookingError { Text(cookingError).foregroundStyle(Color.warningText) }
                }
                .sectionNote()
            }
            .styledRow()
        }
    }

    private func canCook(_ meal: MealPlanner.Meal, _ planner: MealPlanner) -> Bool {
        switch planner.source(meal.meal) {
        case .mine(let recipe): recipe.document?.steps.isEmpty == false
        case .shared: true   // Read when it is opened.
        case .none, .unavailable: false
        }
    }

    /// Opens cooking with these meals. A shared plan is cooked together.
    private func cook(_ meals: [MealPlanner.Meal], _ planner: MealPlanner) {
        openingCooking = true
        cookingError = nil
        Task {
            defer { openingCooking = false }
            var dishes: [CookingDish] = []
            for meal in meals {
                var document: RecipeDocument?
                switch planner.source(meal.meal) {
                case .mine(let recipe): document = recipe.document
                case .shared(let id, _): document = (try? await store.recipes.read(id))?.document
                case .none, .unavailable: break
                }
                if let document, !document.steps.isEmpty { dishes.append(CookingDish(document: document, servings: meal.meal.servings)) }
            }
            guard !dishes.isEmpty else { cookingError = "That recipe has no steps to follow, or can't be opened now."; return }
            if dishes.count < meals.count { cookingError = "A recipe that can't be opened, or has no steps, was left out." }
            cooking = CookingRequest(dishes: dishes, plan: plan)
        }
    }

    private var moreMenu: some View {
        Menu {
            Button { showDetails = true } label: { Label("Tasks, People and Budget", systemImage: "checklist") }
                .accessibilityIdentifier("plan-details")
            if !plan.isSharedViewer {
                Button { showEdit = true } label: { Label("Edit Project…", systemImage: "pencil") }
                    .accessibilityIdentifier("plan-edit")
            }
            Button { showShare = true } label: { Label("Share…", systemImage: "person.2") }
                .accessibilityIdentifier("plan-share")
            Button { showAsList = true } label: { Label("Open as List", systemImage: "list.bullet") }
                .accessibilityIdentifier("plan-open-list")
        } label: {
            Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("More options")
        .accessibilityIdentifier("plan-more")
    }

    private func move(weeks: Int) {
        shown = Calendar.current.date(byAdding: .day, value: 7 * weeks, to: shown) ?? shown
    }

    private func weekSection(_ days: [String], _ theme: Theme) -> some View {
        let dates = days.compactMap { MealWeek.date($0) }
        let title = dates.first.flatMap { first in
            dates.last.map { "\(first.formatted(.dateTime.day().month(.abbreviated))) to \($0.formatted(.dateTime.day().month(.abbreviated)))" }
        } ?? ""
        return Section {
            HStack {
                weekButton("chevron.backward", "Previous week", "plan-previous") { move(weeks: -1) }
                Spacer(minLength: 4)
                Text(title).appFont(size: 17, weight: .semibold).foregroundStyle(theme.text)
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("plan-week")
                Spacer(minLength: 4)
                weekButton("chevron.forward", "Next week", "plan-next") { move(weeks: 1) }
            }
            if !days.contains(MealWeek.day(.now)) {
                Button("This Week") { shown = .now }
                    .frame(minHeight: 44)
                    .foregroundStyle(theme.accent)
                    .accessibilityIdentifier("plan-today")
            }
        }
        .styledRow()
    }

    private func weekButton(_ symbol: String, _ label: String, _ identifier: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).foregroundStyle(Theme.current.accent).frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .accessibilityLabel(label)
        .accessibilityIdentifier(identifier)
    }

    private func daySection(_ day: String, _ meals: [MealPlanner.Meal], _ people: [AssignablePerson], _ planner: MealPlanner,
                            _ theme: Theme) -> some View {
        Section {
            ForEach(meals) { meal in mealRow(meal, people, planner, theme) }
            if planner.canEdit {
                Button { adding = Day(id: day) } label: { Label("Add Meal", systemImage: "plus") }
                    .frame(minHeight: 44)
                    .foregroundStyle(theme.accent)
                    .accessibilityLabel("Add a meal on \(mealDayTitle(day))")
                    .accessibilityIdentifier("plan-add-\(day)")
            } else if meals.isEmpty {
                Text("Nothing planned").foregroundStyle(theme.textSecondary).frame(minHeight: 44)
            }
        } header: {
            // One title: the header's detail text grows far past its title at large text sizes.
            StyleSectionTitle(title: day == MealWeek.day(.now) ? "Today, \(mealDayTitle(day))" : mealDayTitle(day))
        }
        .styledRow()
    }

    private func mealRow(_ meal: MealPlanner.Meal, _ people: [AssignablePerson], _ planner: MealPlanner, _ theme: Theme) -> some View {
        let title = planner.title(meal)
        let cook = meal.item.assigneeKey.flatMap { key in people.first { $0.id == key } }
        let detail = [meal.meal.slot.title, meal.meal.servings.map { $0 == 1 ? "1 serving" : "\($0) servings" },
                      cook.map { $0.isMe ? "You cook" : "\($0.displayName) cooks" }, meal.item.isChecked ? "Eaten" : nil]
            .compactMap { $0 }.joined(separator: " · ")
        return HStack(spacing: 8) {
            Button { editing = meal.item } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).appFont(size: 16).foregroundStyle(theme.text)
                    Text(detail).appFont(size: 12).foregroundStyle(theme.textSecondary)
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("plan-meal-\(title)")
            if planner.canEdit {
                Menu {
                    if canCook(meal, planner) {
                        Button { self.cook([meal], planner) } label: { Label(CookingText.start, systemImage: "frying.pan") }
                    }
                    Button { editing = meal.item } label: { Label("Change…", systemImage: "pencil") }
                    Button { moveDay(meal, by: -1, planner) } label: { Label("Move a Day Earlier", systemImage: "arrow.up") }
                    Button { moveDay(meal, by: 1, planner) } label: { Label("Move a Day Later", systemImage: "arrow.down") }
                    Button(role: .destructive) { removing = meal.item } label: { Label("Remove…", systemImage: "trash") }
                } label: {
                    Image(systemName: "ellipsis").foregroundStyle(theme.textTertiary).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("More for \(title)")
                .accessibilityIdentifier("plan-meal-menu-\(title)")
            }
        }
    }

    private func moveDay(_ meal: MealPlanner.Meal, by days: Int, _ planner: MealPlanner) {
        guard let date = MealWeek.date(meal.meal.date), let new = Calendar.current.date(byAdding: .day, value: days, to: date) else { return }
        var changed = meal.meal
        changed.date = MealWeek.day(new)
        planner.change(meal.item, to: changed)
    }

    private func shoppingSection(_ meals: [MealPlanner.Meal], _ planner: MealPlanner, _ theme: Theme) -> some View {
        let lists = planner.shoppingLists(among: allLists)
        return Section {
            ForEach(lists, id: \.persistentModelID) { list in
                Button { opened = list } label: {
                    Label(list.name, systemImage: "cart")
                        .appFont(size: 16).foregroundStyle(theme.text)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("plan-shopping-list-\(list.name)")
            }
            if !plan.isSharedViewer {
                Button { showShopping = true } label: {
                    Label(lists.isEmpty ? "Make Shopping List…" : "Update Shopping List…", systemImage: "cart.badge.plus")
                }
                .frame(minHeight: 44)
                .foregroundStyle(theme.accent)
                .disabled(meals.allSatisfy { $0.meal.link == nil || $0.item.isChecked })
                .accessibilityIdentifier("plan-shopping")
            }
        } header: {
            StyleSectionTitle(title: "Shopping")
        } footer: {
            Group {
                if meals.allSatisfy({ $0.meal.link == nil }) { Text("Plan a meal from a recipe to make a shopping list from it.") }
            }
            .sectionNote()
        }
        .styledRow()
    }
}
