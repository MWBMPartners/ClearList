//
//  ViewsMealPlanPage.swift
//  Clearlist
//
//  A week's meal plan (ClearList V2 Phase 6): a project of type meal_plan, a row for each day with its meals, and its
//  shopping list. Everything else a project does is one tap away under More. Words are OWNER REVIEW.
//
//  Identifiers: `meal-plan-page`, `plan-week`, `plan-previous`, `plan-next`, `plan-today`, `plan-add-<yyyy-MM-dd>`,
//  `plan-meal-<name>`, `plan-cook-<time of day>`, `plan-shopping`, `plan-shopping-list-<name>`, `plan-more`,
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

    private struct Day: Identifiable {
        let id: String
        var meals: [MealPlanner.Meal] = []
    }
    @ScaledMetric private var dayWidth = 38.0
    @Environment(\.dynamicTypeSize) private var typeSize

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
        PageScroll {
            week(days, theme)
            PageRows(items: days.map { day in Day(id: day, meals: meals.filter { $0.meal.date == day }) }, hex: { hue($0, planner) }) {
                row($0, people, planner, theme)
            }
            shopping(meals, planner, theme)
            KitchenReuseSection(reuse: reuse) { id in
                reused = UUID(uuidString: id).flatMap { Recipe.find($0, in: modelContext) }
            }
            KitchenEstimateLine(estimate: estimate)
        }
        .environment(\.pageHex, plan.accentColorHex)
        .stage { $0
            .accessibilityIdentifier("meal-plan-page")
            .navigationTitle("\(plan.emoji) \(plan.name)")
        }
        .stage { $0
            .inlineTitle()
            .toolbar {
                ToolbarItemGroup(placement: .primaryAction) {
                    weekButton("chevron.backward", "Previous week", "plan-previous", by: -1)
                    weekButton("chevron.forward", "Next week", "plan-next", by: 1)
                }
                ToolbarItem(placement: .primaryAction) { moreMenu }
            }
            .sheet(item: $adding) { AddMealSheet(plan: plan, day: $0.id) }
            .sheet(item: $editing) { MealSheet(plan: plan, item: $0, people: people, days: days) }
            .sheet(isPresented: $showShopping) { ShoppingSheet(plan: plan, days: days) }
            .cookingCover($cooking)
        }
        .stage { $0
            .sheet(isPresented: $showEdit) { ProjectSheet(project: plan) }
            .sheet(isPresented: $showShare) { ShareEntrySheet(list: plan) }
            .insideList(isPresented: $showDetails) { ProjectPage(project: plan, onOpen: onOpen) }
            .insideList(isPresented: $showAsList) { ListDetailView(list: plan) }
            .insideList(item: $opened) { ListDestination(list: $0, onOpen: onOpen) }
            .insideList(item: $reused) { RecipePage(subject: .mine($0)) }
        }
        .stage { $0
            .task(id: meals.map { "\($0.id)|\($0.meal.link ?? "")|\($0.item.isChecked)" }) { await readKitchen(meals) }
            .confirmationDialog("Remove this meal?", isPresented: $removing.isPresent(),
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
            BarIcon("More options", systemImage: "ellipsis")
        }
        .accessibilityLabel("More options")
        .accessibilityIdentifier("plan-more")
    }

    // MARK: The week

    private func weekButton(_ symbol: String, _ label: LocalizedStringKey, _ identifier: String, by weeks: Int) -> some View {
        Button { shown = Calendar.current.date(byAdding: .day, value: 7 * weeks, to: shown) ?? shown } label: { BarIcon(label, systemImage: symbol) }
            .accessibilityLabel(label)
            .accessibilityIdentifier(identifier)
    }

    private func week(_ days: [String], _ theme: Theme) -> some View {
        func short(_ day: String?) -> String { day.flatMap { MealWeek.date($0) }?.formatted(.dateTime.day().month(.abbreviated)) ?? "" }
        let away = HomeDays.between(MealWeek.days(containing: .now)[0], days[0]) ?? 0
        let title = away == 0 ? "This Week" : away == 7 ? "Next Week" : away == -7 ? "Last Week" : "Week of \(short(days.first))"
        return VStack(alignment: .leading, spacing: 4) {
            PageTitle(title, detail: "\(short(days.first)) to \(short(days.last))").environment(\.pageHex, nil).accessibilityIdentifier("plan-week")
            if away != 0 {
                Button { shown = .now } label: {
                    Text("Back to This Week").appFont(size: 15, weight: .semibold).foregroundStyle(PageColors(plan.accentColorHex).accent)
                        .frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("plan-today")
            }
            if let cookingError { PageNote(cookingError, isWarning: true) }
        }
    }

    /// The colour of the day's first recipe.
    private func hue(_ day: Day, _ planner: MealPlanner) -> String? {
        day.meals.first { $0.meal.link != nil }.map { RecipeHue.hex(planner.title($0)) }
    }

    private func row(_ day: Day, _ people: [AssignablePerson], _ planner: MealPlanner, _ theme: Theme) -> some View {
        let isToday = day.id == MealWeek.day(.now)
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6)) : AnyLayout(HStackLayout(spacing: 14))
        return layout {
            date(day.id, isToday: isToday, theme)
            VStack(alignment: .leading, spacing: 0) {
                if day.meals.isEmpty {
                    Text("Nothing planned").appFont(size: theme.bodySize).foregroundStyle(theme.textSecondary).frame(minHeight: 44)
                }
                ForEach(day.meals) { meal in
                    AdaptiveButtons(spacing: 8) {
                        mealButton(meal, people, planner, theme)
                        if isToday, let first = day.meals.first(where: { $0.meal.slot == meal.meal.slot && isOpen($0, planner) }), first.id == meal.id {
                            cookButton(day.meals.filter { $0.meal.slot == meal.meal.slot && isOpen($0, planner) }, planner, theme)
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if planner.canEdit {
                Button { adding = day } label: {
                    Image(systemName: "plus").appFont(size: 18, weight: day.meals.isEmpty ? .semibold : .regular)
                        .foregroundStyle(day.meals.isEmpty ? PageColors(plan.accentColorHex).accent : theme.textTertiary)
                        .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Add a meal on \(mealDayTitle(day.id))")
                .accessibilityIdentifier("plan-add-\(day.id)")
            }
        }
        .padding(.vertical, 6)
        .frame(minHeight: theme.style == .compact ? 48 : 62)
    }

    /// "Fri" over "25"; today in the accent.
    private func date(_ day: String, isToday: Bool, _ theme: Theme) -> some View {
        let date = MealWeek.date(day)
        let ink = isToday ? PageColors(plan.accentColorHex).accent : theme.textSecondary
        return VStack(alignment: theme.style == .ledger ? .leading : .center, spacing: 0) {
            Text(date?.formatted(.dateTime.weekday(.abbreviated)) ?? "").appFont(size: 12, weight: .semibold)
            Text(date?.formatted(.dateTime.day()) ?? "")
                .appNumberFont(size: theme.style == .ledger ? 28 : theme.style == .compact ? 15 : 20, weight: theme.style == .ledger ? .light : .bold)
        }
        .foregroundStyle(ink)
        .fixedSize()
        .frame(minWidth: dayWidth, alignment: theme.style == .ledger ? .leading : .center)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(isToday ? "Today, \(mealDayTitle(day))" : mealDayTitle(day))
        .accessibilityAddTraits(.isHeader)
    }

    /// Not eaten, and its recipe can be followed.
    private func isOpen(_ meal: MealPlanner.Meal, _ planner: MealPlanner) -> Bool { !meal.item.isChecked && canCook(meal, planner) }

    private func cookButton(_ meals: [MealPlanner.Meal], _ planner: MealPlanner, _ theme: Theme) -> some View {
        let slot = meals.first?.meal.slot ?? .other
        return Button { cook(meals, planner) } label: {
            Text("Cook").appFont(size: 15, weight: .semibold).foregroundStyle(theme.onCTA)
                .padding(.horizontal, 18)
                .frame(minHeight: 44)
                .background(theme.cta, in: RoundedRectangle(cornerRadius: theme.fieldRadius, style: .continuous))
                .fixedSize()
        }
        .buttonStyle(.tactile)
        .disabled(openingCooking)
        .accessibilityLabel(slot == .other ? "Cook today's meal" : "Cook today's \(slot.title.lowercased())")
        .accessibilityIdentifier("plan-cook-\(slot.id)")
    }

    private func mealButton(_ meal: MealPlanner.Meal, _ people: [AssignablePerson], _ planner: MealPlanner, _ theme: Theme) -> some View {
        let title = planner.title(meal)
        let cook = meal.item.assigneeKey.flatMap { key in people.first { $0.id == key } }
        let detail = [meal.meal.slot.title, meal.meal.servings.map { "serves \($0)" },
                      cook.map { $0.isMe ? "you cook" : "\($0.displayName) cooks" }, meal.item.isChecked ? "eaten" : nil]
            .compactMap { $0 }.joined(separator: ", ")
        return Button { editing = meal.item } label: {
            PageRow(title: title, detail: detail, isQuiet: meal.item.isChecked) {} trailing: {}
                .environment(\.pageHex, meal.meal.link == nil ? nil : RecipeHue.hex(title))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("plan-meal-\(title)")
        .contextMenu {
            if canCook(meal, planner) {
                Button { self.cook([meal], planner) } label: { Label(CookingText.start, systemImage: "frying.pan") }
            }
            if planner.canEdit {
                Button { moveDay(meal, by: -1, planner) } label: { Label("Move a Day Earlier", systemImage: "arrow.up") }
                Button { moveDay(meal, by: 1, planner) } label: { Label("Move a Day Later", systemImage: "arrow.down") }
                Button(role: .destructive) { removing = meal.item } label: { Label("Remove…", systemImage: "trash") }
            }
        }
    }

    private func moveDay(_ meal: MealPlanner.Meal, by days: Int, _ planner: MealPlanner) {
        guard let date = MealWeek.date(meal.meal.date), let new = Calendar.current.date(byAdding: .day, value: days, to: date) else { return }
        var changed = meal.meal
        changed.date = MealWeek.day(new)
        planner.change(meal.item, to: changed)
    }

    @ViewBuilder private func shopping(_ meals: [MealPlanner.Meal], _ planner: MealPlanner, _ theme: Theme) -> some View {
        let lists = planner.shoppingLists(among: allLists)
        let hasRecipes = meals.contains { $0.meal.link != nil }
        if !lists.isEmpty || !plan.isSharedViewer {
            PageSection("Shopping", note: hasRecipes ? nil : "Plan a meal from a recipe to make a shopping list from it.") {
                ForEach(lists, id: \.persistentModelID) { list in
                    let left = list.orderedItems.filter { !$0.isChecked }.count
                    Button { opened = list } label: {
                        PageRow(title: list.name, detail: left == 0 ? "Nothing left to buy" : left == 1 ? "1 thing to buy" : "\(left) things to buy") {
                            Image(systemName: "cart").appFont(size: theme.bodySize).foregroundStyle(PageColors(plan.accentColorHex).accent)
                                .iconColumn(24).accessibilityHidden(true)
                        } trailing: { PageChevron() }
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("plan-shopping-list-\(list.name)")
                }
                if !plan.isSharedViewer {
                    PageAction(lists.isEmpty ? "Make Shopping List" : "Update Shopping List", symbol: "cart.badge.plus") { showShopping = true }
                        .disabled(meals.allSatisfy { $0.meal.link == nil || $0.item.isChecked })
                        .accessibilityIdentifier("plan-shopping")
                }
            }
        }
    }
}
