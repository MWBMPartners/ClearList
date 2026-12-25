//
//  ServicesKitchen.swift
//  Clearlist
//
//  Gathers what `Kitchen` works from: what was ticked off or on a receipt, receipt prices, and the saved recipes. All on
//  this device; nothing is sent anywhere.
//

import Foundation
import SwiftData

@MainActor
struct KitchenFacts {
    var bought: [Kitchen.Bought] = []
    var prices: [Kitchen.Price] = []
    let today: String

    init(context: ModelContext, now: Date = .now) {
        today = MealWeek.day(now)
        let cutoff = now.addingTimeInterval(-TimeInterval(Kitchen.windowDays) * 86_400)
        let ticked = FetchDescriptor<PurchaseHistory>(predicate: #Predicate { $0.purchasedAt >= cutoff })
        bought = ((try? context.fetch(ticked)) ?? []).map { Kitchen.Bought(name: $0.itemName, day: MealWeek.day($0.purchasedAt)) }
        for receipt in (try? context.fetch(FetchDescriptor<Receipt>())) ?? [] where !receipt.isDeleted {
            let day = MealWeek.day(receipt.receiptDate)
            let scale = pow(10, Double(MinorUnits.exponent(receipt.currency)))
            for item in receipt.items where !item.isDeleted {
                bought.append(Kitchen.Bought(name: item.normalizedName, day: day))
                // Receipts keep prices as Doubles; minor units from here on.
                let minor = (item.unitPrice * scale).rounded()
                if minor.isFinite, minor > 0, minor <= 1_000_000_000 {
                    prices.append(Kitchen.Price(name: item.normalizedName, minor: Int64(minor), currency: receipt.currency, day: day))
                }
            }
        }
    }

    func atHome(_ ingredients: [String]) -> [String: Kitchen.Hint] { Kitchen.atHome(ingredients, bought: bought, today: today) }

    func estimate(_ ingredients: [String]) -> Kitchen.Estimate? {
        let code = CurrencyFormat.currencyCode(shared: AppGroup.defaults, legacy: .standard)
        return Kitchen.estimate(ingredients, prices: prices, preferred: code, today: today)
    }

    func reuse(_ base: [String], candidates: [Kitchen.Dish], excluding: Set<String> = []) -> [Kitchen.Reuse] {
        Kitchen.reuse(base, candidates: candidates, excluding: excluding, bought: bought, today: today)
    }

    /// The saved recipes; `planned` are those on this week's plan.
    static func savedDishes(in context: ModelContext, planned: Set<UUID> = []) -> [Kitchen.Dish] {
        ((try? context.fetch(FetchDescriptor<Recipe>())) ?? []).filter(\.isVisibleToCurrentAccount).compactMap { recipe in
            recipe.document.map {
                Kitchen.Dish(id: recipe.id.uuidString.lowercased(), name: recipe.name, ingredients: $0.ingredients.map(\.name),
                             planned: planned.contains(recipe.id))
            }
        }
    }

    /// The recipes on any meal plan for the week of `now`, for a recipe's own page.
    static func plannedRecipes(in context: ModelContext, now: Date = .now) -> Set<UUID> {
        let week = Set(MealWeek.days(containing: now))
        let plans = ((try? context.fetch(FetchDescriptor<ClearList>())) ?? []).filter {
            !$0.isDeleted && !$0.isArchived && $0.isProject && $0.projectKind == .mealPlan && $0.isVisibleToCurrentAccount
        }
        return Set(plans.flatMap { plan in
            let planner = MealPlanner(plan: plan, context: context)
            return planner.meals.filter { week.contains($0.meal.date) }.compactMap { meal -> UUID? in
                if case .mine(let recipe) = planner.source(meal.meal) { return recipe.id }
                return nil
            }
        })
    }
}

extension AtHome {
    /// From this person's own lists and what they have noted, on this device.
    @MainActor static func page(in context: ModelContext, now: Date = .now) -> Page {
        page(HomeFactsCollector.purchases(in: context, now: now), entries: PantryStore().entries(), now: now, calendar: .current)
    }
}

extension ClearList {
    /// The lists things to buy can be put on: everyday ones this person can add to, as Home orders them.
    @MainActor static func forShopping(_ lists: [ClearList], in context: ModelContext) -> [ClearList] {
        inHomeOrder(lists.filter {
            ListViewSafety.isAvailable($0, in: context) && $0.isEverydayList && !$0.isGroup && !$0.isTemplate && !$0.isArchived
                && !$0.isProject && !$0.isItinerary && $0.parentListID == nil && $0.isVisibleToCurrentAccount && !$0.isSharedViewer
                && SharedListSyncEngine.shared.canAdd(to: $0)
        })
    }

    @MainActor static func newGroceryList(named name: String, in context: ModelContext) -> ClearList {
        let list = ClearList(name: name, emoji: "🛒", listType: .grocery, accentColorHex: "#34C759")
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        try? context.save()
        return list
    }
}
