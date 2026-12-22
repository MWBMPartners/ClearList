//
//  ServicesMealPlanner.swift
//  Clearlist
//
//  A week's plan (ClearList V2 A6): the plan is a project of type meal_plan, a planned meal is one of its items, and its
//  recipe is one of the project's links. Everything here is the list's ordinary editing, so it syncs, merges and works
//  offline as any item does. The shopping list is `MealShopping`'s proposal, applied only for what the person ticked.
//
//  Words are OWNER REVIEW.
//

import Foundation
import SwiftData

@MainActor
struct MealPlanner {
    let plan: ClearList
    let context: ModelContext
    var engine: SharedListSyncEngine = .shared

    /// What others on a shared plan read for a meal whose recipe isn't shared with them.
    static let privateName = "Private recipe"

    private var store: ProjectLinkStore { engine.projectLinks }
    var canEdit: Bool { !plan.isSharedViewer && engine.canAdd(to: plan) }

    // MARK: Meals

    struct Meal: Identifiable {
        let item: ListItem
        let meal: PlannedMeal
        var id: UUID { item.id }
    }

    /// The planned meals, by day, then the order of the day, then the order they were added.
    var meals: [Meal] {
        ListViewSafety.uniqueByID(plan.orderedItems)
            .filter { ListViewSafety.isAvailable($0, in: context) && !$0.isCrossedOut }
            .compactMap { item in item.meal.map { Meal(item: item, meal: $0) } }
            .sorted {
                if $0.meal.date != $1.meal.date { return $0.meal.date < $1.meal.date }
                if $0.meal.slot != $1.meal.slot { return $0.meal.slot.rawValue < $1.meal.slot.rawValue }
                return $0.item.sortOrder < $1.item.sortOrder
            }
    }

    /// Nil when the plan is full or the value is out of bounds.
    @discardableResult
    func add(_ meal: PlannedMeal, named name: String, assignee: AssignablePerson? = nil) -> ListItem? {
        let name = ServerBounds.text(name.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
        guard canEdit, !name.isEmpty else { return nil }
        let item = ListItem(name: name, emoji: "🍽️", sortOrder: plan.nextSortOrder)
        guard item.setMeal(meal) else { return nil }
        if let assignee { item.assign(to: assignee) }
        context.insert(item)
        plan.addItem(item)
        engine.itemAdded(item, in: plan)
        try? context.save()
        return item
    }

    func change(_ item: ListItem, to meal: PlannedMeal, name: String? = nil) {
        guard canEdit, ListViewSafety.isAvailable(item, in: context), item.setMeal(meal) else { return }
        if let name, !name.isEmpty, item.name != name { item.name = name }
        plan.markAsUpdated()
        try? context.save()
    }

    func assign(_ item: ListItem, to person: AssignablePerson?) {
        guard canEdit, ListViewSafety.isAvailable(item, in: context), item.assigneeKey != person?.id else { return }
        item.assign(to: person)
        plan.markAsUpdated()
        engine.itemAssigned(item, in: plan)
        try? context.save()
    }

    func remove(_ item: ListItem) {
        guard canEdit, ListViewSafety.isAvailable(item, in: context), engine.canRemove(item, from: plan) else { return }
        engine.itemWillBeDeleted(item)
        plan.removeItem(item)
        context.delete(item)
        try? context.save()
    }

    /// The same meal on other days, at the same time of day.
    func `repeat`(_ meal: Meal, on days: [String]) {
        for day in days {
            var copy = meal.meal
            copy.date = day
            add(copy, named: meal.item.name)
        }
    }

    // MARK: A meal's recipe

    enum Source {
        /// A meal with no recipe: its name says it.
        case none
        case mine(Recipe)
        /// Someone else's (or one not on this device yet), shared on this plan.
        case shared(recipeID: UUID, name: String)
        /// The link is private to someone else, or gone. Which isn't said.
        case unavailable
    }

    func source(_ meal: PlannedMeal) -> Source {
        guard let id = meal.link.flatMap(UUID.init(uuidString:)) else { return .none }
        if let link = plan.localProjectLinks.first(where: { $0.id == id && $0.kind == .recipe }) {
            return Recipe.find(link.target, in: context).map(Source.mine) ?? .unavailable
        }
        let listed = store.recipes.linked[plan.id]?.first { $0.linkID == id }
        let link = store.links[plan.id]?.links.first { $0.id == id && $0.state == .open && $0.kind == "recipe" }
        guard let target = listed?.recipeID ?? link?.targetID else { return .unavailable }
        if let recipe = Recipe.find(target, in: context) { return .mine(recipe) }
        return .shared(recipeID: target, name: listed?.name ?? link?.name ?? "Recipe")
    }

    /// What the plan shows for a meal: the recipe's own name to whoever can open it, else what the item says.
    func title(_ meal: Meal) -> String {
        guard meal.item.name == Self.privateName else { return meal.item.name }
        switch source(meal.meal) {
        case .mine(let recipe): return recipe.name
        case .shared(_, let name): return name
        case .none, .unavailable: return meal.item.name
        }
    }

    /// The author's choice for a recipe on this shared plan. Nil when the link isn't one of theirs on the server.
    func share(of meal: PlannedMeal) -> RecipeWire.Share? {
        guard store.isShared(plan), let id = meal.link.flatMap(UUID.init(uuidString:)) else { return nil }
        return store.recipes.linked[plan.id]?.first { $0.linkID == id && $0.mine }?.share
    }

    /// Shares (or takes back) the recipe, and names the plan's meals of it to match: the recipe's title when members may
    /// read it, "Private recipe" when not. A name the person wrote themselves stays.
    func share(_ share: RecipeWire.Share, recipe: Recipe, link: UUID) async throws {
        try await store.recipes.share(share, project: plan.id, link: link)
        let (from, to) = share == .none ? (recipe.name, Self.privateName) : (Self.privateName, recipe.name)
        for meal in meals where meal.meal.link == link.uuidString.lowercased() && meal.item.name == from { meal.item.name = to }
        plan.markAsUpdated()
        try? context.save()
    }

    /// Plans a recipe of the person's own. Returns the link, and whether to ask what members may read (a shared plan
    /// where nothing has been chosen yet; until they do, others see "Private recipe").
    func plan(_ recipe: Recipe, date: String, slot: MealShopping.Slot, servings: Int?,
              assignee: AssignablePerson? = nil) async throws -> (item: ListItem, link: UUID, asks: Bool) {
        let link = try await store.link(recipe: recipe, to: plan)
        let onServer = store.isShared(plan) && !plan.localProjectLinks.contains { $0.id == link }
        let share = store.recipes.linked[plan.id]?.first { $0.linkID == link }?.share ?? RecipeWire.Share.none
        let name = onServer && share == .none ? Self.privateName : recipe.name
        let meal = PlannedMeal(date: date, slot: slot, servings: servings, link: link.uuidString)
        guard let item = add(meal, named: name, assignee: assignee) else { throw ProjectError(refusal: .invalidRequest) }
        return (item, link, onServer && share == .none)
    }

    // MARK: Shopping

    /// The shopping lists this plan links to.
    func shoppingLists(among lists: [ClearList]) -> [ClearList] {
        var ids = plan.localProjectLinks.filter { $0.role == .shopping && $0.kind == .list }.map(\.target)
        ids += (store.links[plan.id]?.links ?? []).filter { $0.role == .shopping && $0.state == .open }.compactMap(\.targetID)
        return ids.compactMap { id in lists.first { $0.id == id && ListViewSafety.isAvailable($0, in: context) && !$0.isArchived } }
    }

    /// The plan's link to `list`, if it has one: items it added before carry it.
    func shoppingLink(_ list: ClearList) -> UUID? {
        plan.localProjectLinks.first { $0.target == list.id }?.id
            ?? store.links[plan.id]?.links.first { $0.targetID == list.id && $0.role == .shopping }?.id
    }

    /// The meals' recipes, for `MealShopping`; the meals left out, and why nothing is known about them.
    func recipes(for meals: [Meal]) async -> (meals: [MealShopping.Meal], notes: [UUID: [RecipeDocument.DietaryNote]], left: [Meal]) {
        var found: [MealShopping.Meal] = []
        var notes: [UUID: [RecipeDocument.DietaryNote]] = [:]
        var left: [Meal] = []
        for meal in meals {
            var document: RecipeDocument?
            switch source(meal.meal) {
            case .mine(let recipe): document = recipe.document
            case .shared(let id, _): document = (try? await store.recipes.read(id))?.document
            case .none, .unavailable: break
            }
            guard let document, !document.ingredients.isEmpty else { left.append(meal); continue }
            found.append(MealShopping.Meal(id: meal.item.id.uuidString.lowercased(), date: meal.meal.date, slot: meal.meal.slot,
                                           document: document, servings: meal.meal.servings))
            notes[meal.id] = document.dietary
        }
        return (found, notes, left)
    }
}

/// `MealShopping` against a real list. A plan passes its link to the list, so what it adds can be told from the person's
/// own later; a single recipe added by hand passes none, and what it adds is simply theirs.
@MainActor
struct MealShoppingList {
    let context: ModelContext
    var engine: SharedListSyncEngine = .shared

    /// What could change on `list` for these meals. Nil for more than `MealShopping.maxMeals`.
    func proposal(_ meals: [MealShopping.Meal], on list: ClearList?, link: UUID?) -> MealShopping.Result? {
        let items = list?.items.filter { ListViewSafety.isAvailable($0, in: context) } ?? []
        var shown: [MealShopping.Item] = []
        var added: [MealShopping.Added] = []
        for item in items {
            let id = item.id.uuidString.lowercased()
            let record = item.mealShopping.flatMap { $0.link == link?.uuidString.lowercased() ? $0 : nil }
            if let record { added.append(record.added(itemID: id)) }
            shown.append(MealQuantity.shopping(id: id, name: item.name, quantity: item.quantity, unit: item.unit,
                                               done: item.isChecked || item.isCrossedOut, record: record))
        }
        return MealShopping.propose(meals, items: shown, added: added, assumed: .uk)
    }

    /// Does what the person ticked, and nothing else.
    func apply(_ entries: [MealShopping.Entry], to list: ClearList, link: UUID?, recipeName: String? = nil) {
        guard !list.isSharedViewer, ListViewSafety.isAvailable(list, in: context) else { return }
        let byID = Dictionary(list.items.map { ($0.id.uuidString.lowercased(), $0) }, uniquingKeysWith: { a, _ in a })
        var order = list.nextSortOrder
        for entry in entries {
            let given = MealQuantity.item(entry.amount, unit: entry.unit, pack: entry.pack)
            let record = link.map {
                MealShoppingRecord(key: entry.key, name: entry.name, amount: entry.amount, unit: entry.unit, pack: entry.pack,
                                   link: $0.uuidString)
            }
            switch entry.kind {
            case .add:
                guard engine.canAdd(to: list) else { continue }
                let name = ServerBounds.text(entry.name, limit: ServerBounds.nameLength)
                let style = CustomEmojiService.listItemStyle(name, in: context)
                let item = ListItem(name: name, emoji: style.emoji, quantity: given.quantity, unit: given.unit,
                                    category: style.category, recipeSource: recipeName, sortOrder: order)
                order += 1
                // The record holds the name the item was given.
                if var record { record.name = name; item.setMealShopping(record) }
                context.insert(item)
                list.addItem(item)
                engine.itemAdded(item, in: list)
            case .change:
                guard let item = entry.itemID.flatMap({ byID[$0] }) else { continue }
                item.quantity = given.quantity
                item.unit = given.unit
                if var record { record.name = item.name; item.setMealShopping(record) }
                list.markAsUpdated()
            case .remove:
                guard let item = entry.itemID.flatMap({ byID[$0] }), engine.canRemove(item, from: list) else { continue }
                engine.itemWillBeDeleted(item)
                list.removeItem(item)
                context.delete(item)
            case .onList, .keepEdited:
                continue
            }
        }
        try? context.save()
    }
}
