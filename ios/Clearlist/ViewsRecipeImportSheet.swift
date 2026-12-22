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

    private var accentColor: Color {
        Theme.current.listBaseColor(list.accentColorHex)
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
            .navigationTitle("Import Recipe")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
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
            VStack(spacing: 0) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        ingredientRows(recipe)
                    }
                    .padding(.top, 16)
                    .readableWidth()
                }
                addBar(recipe)
            }
        } else {
            VStack(spacing: 10) {
                Image(systemName: "list.bullet.clipboard")
                    .appFont(size: 34)
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
                Text("Ingredients appear here")
                    .appFont(size: 17, weight: .semibold)
                Text("Import a recipe above and its ingredients are listed here, ready to add to \(list.name).")
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 32)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    /// The top half once read: what the recipe is, its picture and method,
    /// and where it came from.
    private func recipeSource(_ recipe: ParsedRecipe) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let image = recipe.imageURL.flatMap(URL.init(string:)), image.scheme == "https" {
                    AsyncImage(url: image) { picture in
                        picture.resizable().scaledToFill()
                    } placeholder: {
                        Theme.current.field
                    }
                    .frame(height: 140)
                    .frame(maxWidth: .infinity)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .accessibilityHidden(true)
                }
                recipeHeader(recipe)
                if let host = URL(string: recipe.sourceURL)?.host() {
                    Label(host, systemImage: "link")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }
                if !recipe.instructions.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Method")
                            .appFont(size: 15, weight: .semibold)
                        ForEach(recipe.instructions.indices, id: \.self) { index in
                            HStack(alignment: .firstTextBaseline, spacing: 8) {
                                Text("\(index + 1).")
                                    .appFont(size: 14, weight: .semibold)
                                    .foregroundStyle(accentColor)
                                    .monospacedDigit()
                                Text(recipe.instructions[index])
                                    .appFont(size: 14)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            .padding(20)
            .readableWidth()
        }
        .accessibilityIdentifier("recipe-source")
    }

    // MARK: URL Input

    private var urlInputView: some View {
        VStack(spacing: 24) {
            Spacer()

            Image(systemName: "fork.knife.circle")
                .appFont(size: 56)
                .foregroundStyle(accentColor)

            Text("Paste a link to a recipe to import its ingredients")
                .appFont(size: 16)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 24)

            VStack(spacing: 12) {
                TextField("Recipe link", text: $urlText, prompt: Text("https://example.com/recipe"))
                    .textFieldStyle(.roundedBorder)
                    #if canImport(UIKit)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    #endif
                    .autocorrectionDisabled()
                    .padding(.horizontal, 24)

                if let error = errorMessage {
                    Text(error)
                        .appFont(size: 13)
                        .foregroundStyle(Color.warningText)
                        .padding(.horizontal, 24)
                }

                Button {
                    fetchRecipe()
                } label: {
                    if isLoading {
                        ProgressView()
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 14)
                            .accessibilityLabel("Importing")
                    } else {
                        Text("Import Recipe")
                            .accentButton(color: AppTheme.brand)
                    }
                }
                .buttonStyle(.tactile)
                .disabled(urlText.trimmingCharacters(in: .whitespaces).isEmpty || isLoading)
                .padding(.horizontal, 24)
            }

            Spacer()
            Spacer()
        }
    }

    // MARK: Recipe Preview

    private func recipePreview(_ recipe: ParsedRecipe) -> some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    recipeHeader(recipe)
                        .padding(.horizontal, 20)
                        .padding(.top, 16)
                    ingredientRows(recipe)
                }
                .readableWidth()
            }
            addBar(recipe)
        }
    }

    private func recipeHeader(_ recipe: ParsedRecipe) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(recipe.name)
                .appFont(size: 22, weight: .bold)

            HStack(spacing: 16) {
                if let servings = recipe.servings {
                    Label(servings, systemImage: "person.2")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }
                if let prep = recipe.prepTime {
                    Label("Prep: \(prep)", systemImage: "clock")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }
                if let cook = recipe.cookTime {
                    Label("Cook: \(cook)", systemImage: "flame")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }
            }
        }
    }

    @ViewBuilder
    private func ingredientRows(_ recipe: ParsedRecipe) -> some View {
        HStack {
            Text("\(includedIngredients.count) of \(recipe.ingredients.count) selected")
                .appFont(size: 14)
                .foregroundStyle(.secondary)
            Spacer()
            Button(includedIngredients.count == recipe.ingredients.count ? "Deselect All" : "Select All") {
                if includedIngredients.count == recipe.ingredients.count {
                    includedIngredients.removeAll()
                } else {
                    includedIngredients = Set(0..<recipe.ingredients.count)
                }
            }
            .appFont(size: 14, weight: .medium)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
            .padding(.vertical, -13)
        }
        .padding(.horizontal, 20)

        ForEach(recipe.ingredients.indices, id: \.self) { index in
            let isSelected = includedIngredients.contains(index)
            Button {
                if isSelected {
                    _ = includedIngredients.remove(index)
                } else {
                    _ = includedIngredients.insert(index)
                }
            } label: {
                HStack(spacing: 12) {
                    Image(systemName: isSelected
                          ? "checkmark.circle.fill"
                          : "circle")
                        .foregroundStyle(isSelected ? accentColor : Color.systemGray4)

                    Text(recipe.ingredients[index])
                        .appFont(size: 15)
                        .foregroundStyle(.primary)
                        .multilineTextAlignment(.leading)

                    Spacer()
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 8)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(isSelected ? .isSelected : [])

            if index < recipe.ingredients.count - 1 {
                Divider().padding(.leading, 52)
            }
        }
    }

    private func addBar(_ recipe: ParsedRecipe) -> some View {
        VStack(spacing: 0) {
            Divider()
            Button {
                addIngredientsToList(recipe)
            } label: {
                Text("Add ^[\(includedIngredients.count) Item](inflect: true) to \(list.name)")
                    .accentButton(color: AppTheme.brand)
            }
            .buttonStyle(.tactile)
            .disabled(includedIngredients.isEmpty)
            .padding(.horizontal, 20)
            .padding(.top, 14)
            .padding(.bottom, 28)
            .readableWidth()
        }
        .background(Theme.current.surface)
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

        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif

        dismiss()
    }
}
