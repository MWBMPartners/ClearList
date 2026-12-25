//
//  ViewsRecipeImportSheet.swift
//  Clearlist
//
//  Import recipe ingredients from a URL via Schema.org JSON-LD parsing.
//  Two-phase flow: URL input → ingredient review/select → add to list.
//  Half-folded, the recipe (its link, then what was read: name, picture,
//  method) stands on the upright top half and the ingredients it found lie on
//  the flat bottom half, ready to add.
//

import SwiftUI
import SwiftData

struct RecipeImportSheet: View {
    let list: ClearList
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss

    @State private var urlText = ""
    @State private var isLoading = false
    @State private var errorMessage: String?
    @State private var parsedRecipe: ParsedRecipe?
    @State private var includedIngredients: Set<Int> = []

    init(list: ClearList, recipe: ParsedRecipe? = nil) {
        self.list = list
        _parsedRecipe = State(initialValue: recipe)
        _includedIngredients = State(initialValue: Set(recipe?.ingredients.indices ?? 0..<0))
    }

    var body: some View {
        NavigationStack {
            Group {
                // iCloud or a sharer can delete the list while this sheet is open.
                if !ListViewSafety.isAvailable(list, in: modelContext) {
                    Color.clear.onAppear { dismiss() }
                } else {
                    FoldArrangement { posture in
                        // The flat bottom half (or the whole sheet).
                        if posture.isFolded {
                            foldedIngredients
                        } else if let recipe = parsedRecipe {
                            recipePreview(recipe)
                        } else {
                            urlInputView
                        }
                    } secondary: { _ in
                        // The upright top half: the recipe itself.
                        if let recipe = parsedRecipe {
                            recipeSource(recipe)
                        } else {
                            urlInputView
                        }
                    }
                }
            }
            .styledCanvas()
            .environment(\.pageHex, list.accentColorHex)
            .navigationTitle("Import Recipe")
            .inlineTitle()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
            }
        }
    }

    // MARK: Half-folded

    /// The bottom half: the ingredients found, ready to add (or where they'll be).
    @ViewBuilder private var foldedIngredients: some View {
        if let recipe = parsedRecipe {
            PageScroll { ingredientRows(recipe) }.pageFoot { addButton(recipe) }
        } else {
            PageScroll {
                PageTitle("Ingredients appear here",
                          detail: "Import a recipe above and its ingredients are listed here, ready to add to \(list.name).")
            }
        }
    }

    /// The top half once read: what the recipe is, its picture and method,
    /// and where it came from.
    private func recipeSource(_ recipe: ParsedRecipe) -> some View {
        PageScroll {
            if let image = recipe.imageURL.flatMap(URL.init(string:)), image.scheme == "https" {
                // The page's own address for it, so it goes through the capped loader. The person asked for this page.
                RecipePictureView(url: image.absoluteString, ownRecipe: true, height: 140).id(image)
            }
            title(recipe, URL(string: recipe.sourceURL)?.host())
            if !recipe.instructions.isEmpty {
                PageSection("Method") {
                    ForEach(recipe.instructions.indices, id: \.self) { index in
                        PageRow(title: recipe.instructions[index], isProse: true) {
                            Text("\(index + 1)").appNumberFont(size: 15, weight: .semibold)
                                .foregroundStyle(PageColors(list.accentColorHex).accent)
                        } trailing: {}
                    }
                }
            }
        }
        .accessibilityIdentifier("recipe-source")
    }

    // MARK: URL Input

    private var urlInputView: some View {
        PageScroll {
            PageSection("Recipe link", note: "Its ingredients are read from the page, and you choose which go on \(list.name).") {
                TextField("Recipe link", text: $urlText, prompt: Text("https://example.com/recipe"))
                    .urlKeyboard()
                    .autocorrectionDisabled()
                    .appFont(size: Theme.current.bodySize)
                    .frame(minHeight: Theme.current.rowHeight)
            }
            if let errorMessage { PageNote(errorMessage, isWarning: true) }
        }
        .pageFoot {
            if isLoading {
                ProgressView().frame(minHeight: 52).accessibilityLabel("Importing")
            } else {
                PageButton(title: "Import Recipe", isPrimary: true) { fetchRecipe() }
                    .disabled(urlText.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
    }

    // MARK: Recipe Preview

    private func recipePreview(_ recipe: ParsedRecipe) -> some View {
        PageScroll {
            title(recipe)
            ingredientRows(recipe)
        }
        .pageFoot { addButton(recipe) }
    }

    private func title(_ recipe: ParsedRecipe, _ source: String? = nil) -> some View {
        let facts = [recipe.servings.map { "Serves \($0)" }, recipe.prepTime.map { "Prep \($0)" }, recipe.cookTime.map { "Cook \($0)" }, source]
            .compactMap(\.self)
        return PageTitle(recipe.name, detail: facts.isEmpty ? nil : facts.joined(separator: " · "))
    }

    private func ingredientRows(_ recipe: ParsedRecipe) -> some View {
        let all = includedIngredients.count == recipe.ingredients.count
        return PageSection(title: "Ingredients", trailing: {
            Button(all ? "Deselect All" : "Select All") { includedIngredients = all ? [] : Set(recipe.ingredients.indices) }
                .appFont(size: 14, weight: .medium)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
                .padding(.vertical, -13)
        }) {
            ForEach(recipe.ingredients.indices, id: \.self) { index in
                let isSelected = includedIngredients.contains(index)
                Button { includedIngredients.formSymmetricDifference([index]) } label: {
                    PageRow(title: recipe.ingredients[index], isProse: true) { PageTick(isOn: isSelected) } trailing: {}
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
    }

    private func addButton(_ recipe: ParsedRecipe) -> some View {
        PageButton(title: includedIngredients.count == 1 ? "Add 1 Item to \(list.name)" : "Add \(includedIngredients.count) Items to \(list.name)",
                   isPrimary: true) { addIngredientsToList(recipe) }
            .disabled(includedIngredients.isEmpty)
    }

    // MARK: Actions

    private func fetchRecipe() {
        guard !isLoading else { return }
        let trimmed = urlText.trimmingCharacters(in: .whitespaces)
        let urlStr = trimmed.hasPrefix("http") ? trimmed : "https://\(trimmed)"

        isLoading = true
        errorMessage = nil

        Task {
            do {
                let recipe = try await RecipeImportService.importRecipe(from: urlStr)
                includedIngredients = Set(recipe.ingredients.indices)
                parsedRecipe = recipe
            } catch {
                errorMessage = ErrorText.message(for: error)
            }
            isLoading = false
        }
    }

    private func addIngredientsToList(_ recipe: ParsedRecipe) {
        // iCloud or a sharer can delete the list while the recipe is loading.
        guard ListViewSafety.isAvailable(list, in: modelContext), !list.isSharedViewer else { dismiss(); return }
        let nextOrder = list.nextSortOrder

        let chosen = includedIngredients.sorted().filter { recipe.ingredients.indices.contains($0) }
        for (offset, index) in chosen.enumerated() {
            let ingredient = recipe.ingredients[index]
            let match = CustomEmojiService.listItemStyle(ingredient, in: modelContext)

            let item = ListItem(
                name: ingredient,
                emoji: match.emoji,
                category: match.category,
                recipeSource: recipe.name,
                sortOrder: nextOrder + offset
            )
            list.addItem(item)
            // Collaborators on a shared list get the ingredients like any other add.
            SharedListSyncEngine.shared.itemAdded(item, in: list)
        }

        // V1 links the Recipe model to this list (cascade-deleted when the list is deleted); V2 keeps it in the library.
        let recipeModel = Recipe(
            name: recipe.name,
            sourceURL: recipe.sourceURL,
            imageURL: recipe.imageURL,
            servings: recipe.servings,
            prepTime: recipe.prepTime,
            cookTime: recipe.cookTime,
            ingredients: recipe.ingredients,
            instructions: recipe.instructions
        )
        recipeModel.list = V2Flags.shell() ? nil : list
        modelContext.insert(recipeModel)
        try? modelContext.save()   // so the new row keeps its identity (see `AddHouseholdMemberSheet`)

        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif

        dismiss()
    }
}
