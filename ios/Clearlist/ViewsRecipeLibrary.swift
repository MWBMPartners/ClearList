//
//  ViewsRecipeLibrary.swift
//  Clearlist
//
//  ClearList V2's recipe library (BRIEF §2.7), opened from Lists' header beside Inbox and Archive: the meal plans, and
//  every recipe on the device with search and favourites. Words are OWNER REVIEW.
//
//  Identifiers: `recipe-library`, `recipes-add`, `recipes-add-hand`, `recipes-add-link`, `recipes-add-text`,
//  `recipes-add-photo`, `recipes-add-inbox`, `recipes-pantry`, `recipes-favourites`, `recipes-new-plan`, `recipes-plan-<name>`,
//  `recipe-row-<name>`, `recipes-done`.
//

import SwiftData
import SwiftUI

struct RecipeLibraryView: View {
    /// Opens the Smart Inbox (the sheet closes first); nil while smart filing is off.
    var openInbox: (() -> Void)? = nil

    private enum Route: Hashable { case recipe(UUID), plan(UUID), pantry }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Query(sort: \Recipe.name) private var recipes: [Recipe]
    @Query private var allLists: [ClearList]

    @State private var path: [Route] = []
    @State private var search = ""
    @State private var favouritesOnly = false
    @State private var writing = false
    @State private var way: RecipeImportFlow.Way?

    private var plans: [ClearList] {
        ClearList.inHomeOrder(allLists.filter {
            ListViewSafety.isAvailable($0, in: modelContext) && $0.isProject && $0.projectKind == .mealPlan && !$0.isArchived
                && !$0.isTemplate && $0.isVisibleToCurrentAccount
        })
    }

    private var shown: [Recipe] {
        recipes.filter {
            $0.isVisibleToCurrentAccount && (!favouritesOnly || $0.isFavourite)
                && (search.isEmpty || RecipeSearch.matches(search, title: $0.name, ingredients: $0.ingredientLines, tags: $0.tags))
        }
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack(path: $path) {
            List {
                if search.isEmpty {
                    planSection(theme)
                    homeSection(theme)
                }
                recipeSection(theme)
            }
            .styledList()
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
            .styledCanvas()
            .accessibilityIdentifier("recipe-library")
            .navigationTitle("Recipes")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .searchable(text: $search, prompt: "Title, ingredient or tag")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }.accessibilityIdentifier("recipes-done")
                }
                ToolbarItem(placement: .primaryAction) { addMenu(theme) }
            }
            .navigationDestination(for: Route.self) { route in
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
        .sheet(isPresented: $writing) { RecipeEditorSheet { path.append(.recipe($0.id)) } }
        .sheet(item: $way) { way in RecipeImportFlow(way: way) { path.append(.recipe($0.id)) } }
    }

    private func addMenu(_ theme: Theme) -> some View {
        Menu {
            Button { writing = true } label: { Label("By Hand", systemImage: "pencil") }
                .accessibilityIdentifier("recipes-add-hand")
            Button { way = .link } label: { Label(RecipeImportFlow.Way.link.title, systemImage: "link") }
                .accessibilityIdentifier("recipes-add-link")
            Button { way = .text } label: { Label(RecipeImportFlow.Way.text.title, systemImage: "doc.on.clipboard") }
                .accessibilityIdentifier("recipes-add-text")
            Button { way = .photo } label: { Label(RecipeImportFlow.Way.photo.title, systemImage: "photo") }
                .accessibilityIdentifier("recipes-add-photo")
            if let openInbox {
                Button { openInbox() } label: { Label("Send to Smart Inbox", systemImage: "tray") }
                    .accessibilityIdentifier("recipes-add-inbox")
            }
        } label: {
            Image(systemName: "plus").frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("Add Recipe")
        .accessibilityIdentifier("recipes-add")
    }

    private func planSection(_ theme: Theme) -> some View {
        Section {
            ForEach(plans, id: \.persistentModelID) { plan in
                NavigationLink(value: Route.plan(plan.id)) {
                    Label(plan.name, systemImage: "calendar").appFont(size: 16).foregroundStyle(theme.text).frame(minHeight: 44)
                }
                .accessibilityIdentifier("recipes-plan-\(plan.name)")
            }
            if plans.isEmpty {
                Button {
                    let plan = ProjectEdits.create(name: "Meal plan", type: .mealPlan, date: nil, budget: nil, in: modelContext)
                    try? modelContext.save()
                    path.append(.plan(plan.id))
                } label: {
                    Label("Plan This Week's Meals", systemImage: "calendar.badge.plus")
                }
                .frame(minHeight: 44)
                .foregroundStyle(theme.accent)
                .accessibilityIdentifier("recipes-new-plan")
            }
        } header: {
            StyleSectionTitle(title: "Meal plans")
        }
        .styledRow()
    }

    private func homeSection(_ theme: Theme) -> some View {
        Section {
            NavigationLink(value: Route.pantry) {
                Label("What’s at Home", systemImage: "house").appFont(size: 16).foregroundStyle(theme.text).frame(minHeight: 44)
            }
            .accessibilityIdentifier("recipes-pantry")
        }
        .styledRow()
    }

    private func recipeSection(_ theme: Theme) -> some View {
        Section {
            Toggle("Favourites only", isOn: $favouritesOnly)
                .frame(minHeight: 44)
                .accessibilityIdentifier("recipes-favourites")
            if recipes.isEmpty {
                VStack(spacing: 8) {
                    Text("No Recipes Yet").appFont(size: 20, weight: .bold).foregroundStyle(theme.text)
                        .accessibilityAddTraits(.isHeader)
                    Text("Add one by hand, from a link, from text or from a photo.")
                        .appFont(size: 15).foregroundStyle(theme.textSecondary).multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
            } else if shown.isEmpty {
                Text(favouritesOnly && search.isEmpty ? "No favourites yet." : "Nothing matches.")
                    .foregroundStyle(theme.textSecondary).frame(minHeight: 44)
            }
            ForEach(shown, id: \.persistentModelID) { recipe in
                NavigationLink(value: Route.recipe(recipe.id)) {
                    HStack(spacing: 8) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(recipe.name).appFont(size: 16).foregroundStyle(theme.text)
                            let detail = (recipe.tags + [recipe.sourceURL.flatMap(RecipeReading.host)].compactMap { $0 }).joined(separator: " · ")
                            if !detail.isEmpty { Text(detail).appFont(size: 12).foregroundStyle(theme.textSecondary) }
                        }
                        Spacer(minLength: 6)
                        if recipe.isFavourite {
                            Image(systemName: "heart.fill").foregroundStyle(theme.accent).accessibilityLabel("Favourite")
                        }
                    }
                    .frame(minHeight: 44)
                }
                .accessibilityIdentifier("recipe-row-\(recipe.name)")
            }
        } header: {
            StyleSectionTitle(title: "Recipes")
        }
        .styledRow()
    }
}
