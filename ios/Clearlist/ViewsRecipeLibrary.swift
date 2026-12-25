//
//  ViewsRecipeLibrary.swift
//  Clearlist
//
//  ClearList V2's recipes (BRIEF §2.7), opened from Lists' header beside Inbox and Archive: every recipe on the device
//  with search and favourites, then the meal plans and what is probably at home. Words are OWNER REVIEW.
//
//  Identifiers: `recipe-library`, `recipes-add`, `recipes-add-hand`, `recipes-add-link`, `recipes-add-text`,
//  `recipes-add-photo`, `recipes-add-inbox`, `recipes-all`, `recipes-favourites`, `recipes-ready`, `recipe-row-<name>`,
//  `recipes-new-plan`, `recipes-plan-<name>`, `recipes-pantry`, `recipes-done`.
//

import SwiftData
import SwiftUI

struct RecipeLibraryView: View {
    /// Opens the Smart Inbox (the sheet closes first); nil while smart filing is off.
    var openInbox: (() -> Void)? = nil

    private enum Route: Hashable { case recipe(UUID), plan(UUID), pantry }

    private enum Show: String, CaseIterable {
        case all, favourites, ready
        var title: String {
            switch self {
            case .all: "All"
            case .favourites: "Favourites"
            case .ready: "Can Cook Now"
            }
        }
    }

    /// Read from each recipe once, not at every drawing.
    private struct Facts { var time: String?, toBuy: Int? }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Query(sort: \Recipe.name) private var recipes: [Recipe]
    @Query private var allLists: [ClearList]
    @ScaledMetric private var tileWidth = 150.0

    @State private var path: [Route] = []
    @State private var search = ""
    @State private var show = Show.all
    @State private var writing = false
    @State private var way: RecipeImportFlow.Way?
    @State private var facts: [UUID: Facts] = [:]
    @State private var home = AtHome.Page()

    private var plans: [ClearList] {
        ClearList.inHomeOrder(allLists.filter {
            ListViewSafety.isAvailable($0, in: modelContext) && $0.isProject && $0.projectKind == .mealPlan && !$0.isArchived
                && !$0.isTemplate && $0.isVisibleToCurrentAccount
        })
    }

    private var mine: [Recipe] { recipes.filter(\.isVisibleToCurrentAccount) }

    private func shown(_ mine: [Recipe]) -> [Recipe] {
        mine.filter {
            (show != .favourites || $0.isFavourite) && (show != .ready || facts[$0.id]?.toBuy == 0)
                && (search.isEmpty || RecipeSearch.matches(search, title: $0.name, ingredients: $0.ingredientLines, tags: $0.tags))
        }
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack(path: $path) {
            page(theme)
                .accessibilityIdentifier("recipe-library")
                .navigationTitle("Recipes")
                .toolbar(removing: .title)
                .inlineTitle()
                .searchable(text: $search, prompt: "Title, ingredient or tag")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        BarButton("Done", systemImage: "checkmark") { dismiss() }.accessibilityIdentifier("recipes-done")
                    }
                    ToolbarItem(placement: .primaryAction) {
                        Menu { ForEach(ways, id: \.id) { way in Button(action: way.open) { Label(way.title, systemImage: way.symbol) }.accessibilityIdentifier(way.id) } } label: {
                            BarIcon("Add Recipe", systemImage: "plus")
                        }
                        .accessibilityLabel("Add Recipe")
                        .accessibilityIdentifier("recipes-add")
                    }
                }
                .pushes(for: Route.self) { route in
                    switch route {
                    case .recipe(let id):
                        if let recipe = recipes.first(where: { $0.id == id && !$0.isDeleted }) {
                            RecipePage(subject: .mine(recipe))
                        } else {
                            ContentUnavailableView("Recipe Not Available", systemImage: "book.closed", description: Text("It was deleted."))
                        }
                    case .pantry:
                        PantryView()
                    case .plan(let id):
                        if let plan = allLists.first(where: { $0.id == id && ListViewSafety.isAvailable($0, in: modelContext) }) {
                            ListDestination(list: plan) { path.append(.plan($0.id)) }
                        } else {
                            ContentUnavailableView("Plan Not Available", systemImage: "calendar",
                                                   description: Text("It was deleted or is no longer shared with you."))
                        }
                    }
                }
        }
        .tint(theme.accent)
        .appStyled()
        .task(id: path.isEmpty) { if path.isEmpty { await read() } }
        .onChange(of: recipes.map(\.persistentModelID)) { Task { await read() } }
        .sheet(isPresented: $writing) { RecipeEditorSheet { path.append(.recipe($0.id)) } }
        .sheet(item: $way) { way in RecipeImportFlow(way: way) { path.append(.recipe($0.id)) } }
    }

    private func read() async {
        home = AtHome.page(in: modelContext)
        if !home.isReady, show == .ready { show = .all }
        let today = MealWeek.day(.now)
        for (index, recipe) in mine.enumerated() where !recipe.isDeleted {
            if index % 20 == 19 { await Task.yield() }
            guard !Task.isCancelled, !recipe.isDeleted, let document = recipe.document else { continue }
            facts[recipe.id] = Facts(time: RecipeLineText.time(document),
                                     toBuy: AtHome.toBuy(document.ingredients.filter { !$0.optional }.map(\.name), page: home, today: today))
        }
    }

    // MARK: Adding

    private var ways: [(id: String, title: String, symbol: String, open: () -> Void)] {
        [("recipes-add-hand", "By Hand", "pencil", { writing = true }),
         ("recipes-add-link", RecipeImportFlow.Way.link.title, "link", { way = .link }),
         ("recipes-add-text", RecipeImportFlow.Way.text.title, "doc.on.clipboard", { way = .text }),
         ("recipes-add-photo", RecipeImportFlow.Way.photo.title, "photo", { way = .photo })]
            + (openInbox.map { [("recipes-add-inbox", "Send to Smart Inbox", "tray", $0)] } ?? [])
    }

    // MARK: The page

    private func page(_ theme: Theme) -> some View {
        let mine = mine
        let shown = shown(mine)
        return PageScroll {
            if search.isEmpty {
                PageTitle("Recipes")
                if theme.style == .ledger, !mine.isEmpty { count(mine, theme) }
            }
            if mine.isEmpty {
                PageSection("Add your first recipe") {
                    ForEach(ways, id: \.id) { PageAction($0.title, symbol: $0.symbol, action: $0.open) }
                }
            } else {
                PageChips(choices: Show.allCases.filter { $0 != .ready || home.isReady }, title: \.title,
                          identifier: { "recipes-\($0.rawValue)" }, chosen: $show)
                if shown.isEmpty {
                    PageNote(!search.isEmpty ? "Nothing matches." : show == .favourites ? "No favourites yet. Tap the heart on a recipe."
                        : "Every recipe needs something you may not have.")
                } else {
                    PageRows(items: shown, isPlain: true, hex: { RecipeHue.hex($0.name) }) { row($0, theme) }
                }
            }
            if search.isEmpty { tiles }
        }
    }

    /// Ledger opens with its big figure.
    private func count(_ mine: [Recipe], _ theme: Theme) -> some View {
        let ready = mine.filter { facts[$0.id]?.toBuy == 0 }.count
        return HStack(spacing: 18) {
            Text("\(mine.count)").appNumberFont(size: 64, weight: .light).foregroundStyle(theme.text)
            Text((mine.count == 1 ? "recipe" : "recipes") + (ready > 0 ? ", \(ready) you can likely cook now" : ""))
                .appFont(size: 16).foregroundStyle(theme.textSecondary)
        }
        .accessibilityElement(children: .combine)
    }

    private func row(_ recipe: Recipe, _ theme: Theme) -> some View {
        let facts = facts[recipe.id]
        let words = (recipe.tags + [recipe.sourceURL.flatMap(RecipeReading.host)].compactMap { $0 }).joined(separator: " · ")
        return NavigationLink(value: Route.recipe(recipe.id)) {
            PageRow(title: recipe.name, detail: facts?.toBuy.map(AtHome.summary) ?? (words.isEmpty ? nil : words)) {
                if theme.style != .ledger { ColorMarker(hex: RecipeHue.hex(recipe.name), symbol: "fork.knife", size: 34) }
            } trailing: {
                if recipe.isFavourite {
                    Image(systemName: "heart.fill").appFont(size: 13).foregroundStyle(PageColors(RecipeHue.hex(recipe.name)).accent)
                        .accessibilityLabel("Favourite")
                }
                if let time = facts?.time {
                    Text(time).appNumberFont(size: theme.style == .compact ? 13 : 15)
                        .foregroundStyle(theme.style == .tint ? PageColors(RecipeHue.hex(recipe.name)).accent : theme.textSecondary)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("recipe-row-\(recipe.name)")
    }

    private var tiles: some View {
        let week = Set(MealWeek.days(containing: .now))
        return LazyVGrid(columns: [GridItem(.adaptive(minimum: tileWidth), spacing: 12)], alignment: .leading, spacing: 12) {
            ForEach(plans, id: \.persistentModelID) { plan in
                let meals = MealPlanner(plan: plan, context: modelContext).meals.filter { week.contains($0.meal.date) }.count
                NavigationLink(value: Route.plan(plan.id)) {
                    PageTile(title: plan.name, detail: meals == 0 ? "Nothing planned this week" : meals == 1 ? "1 meal this week" : "\(meals) meals this week")
                }
                .accessibilityIdentifier("recipes-plan-\(plan.name)")
            }
            if plans.isEmpty {
                Button {
                    let plan = ProjectEdits.create(name: "Meal plan", type: .mealPlan, date: nil, budget: nil, in: modelContext)
                    try? modelContext.save()
                    path.append(.plan(plan.id))
                } label: { PageTile(title: "Meal Plan", detail: "Plan this week’s meals") }
                    .accessibilityIdentifier("recipes-new-plan")
            }
            if home.isShown {
                NavigationLink(value: Route.pantry) {
                    PageTile(title: "What’s at Home", detail: home.isReady ? "\(home.enough.count) things you likely have" : "What you noted")
                }
                .accessibilityIdentifier("recipes-pantry")
            }
        }
        .buttonStyle(.plain)
    }
}
