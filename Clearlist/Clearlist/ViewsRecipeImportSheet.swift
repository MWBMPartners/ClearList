//
//  ViewsRecipeImportSheet.swift
//  Clearlist
//
//  Import recipe ingredients from a URL via Schema.org JSON-LD parsing.
//  Two-phase flow: URL input → ingredient review/select → add to list.
//

import SwiftUI
import Combine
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

    private var accentColor: Color {
        Color(hex: list.accentColorHex)
    }

    var body: some View {
        NavigationStack {
            Group {
                if let recipe = parsedRecipe {
                    recipePreview(recipe)
                } else {
                    urlInputView
                }
            }
            .navigationTitle("Import Recipe")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                #if canImport(UIKit)
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") { dismiss() }
                }
                #else
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                #endif
            }
        }
    }

    // MARK: URL Input

    private var urlInputView: some View {
        VStack(spacing: 24) {
            Spacer()

            Image(systemName: "fork.knife.circle")
                .font(.system(size: 56))
                .foregroundStyle(accentColor)

            Text("Paste a recipe URL to import ingredients")
                .font(.system(size: 16))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 24)

            VStack(spacing: 12) {
                TextField("https://example.com/recipe...", text: $urlText)
                    .textFieldStyle(.roundedBorder)
                    #if canImport(UIKit)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    #endif
                    .autocorrectionDisabled()
                    .padding(.horizontal, 24)

                if let error = errorMessage {
                    Text(error)
                        .font(.system(size: 13))
                        .foregroundStyle(.red)
                        .padding(.horizontal, 24)
                }

                Button {
                    fetchRecipe()
                } label: {
                    if isLoading {
                        ProgressView()
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 14)
                    } else {
                        Text("Import Recipe")
                            .font(.system(size: 17, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 14)
                            .background(accentColor, in: RoundedRectangle(cornerRadius: 12))
                    }
                }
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
                    VStack(alignment: .leading, spacing: 8) {
                        Text(recipe.name)
                            .font(.system(size: 22, weight: .bold))

                        HStack(spacing: 16) {
                            if let servings = recipe.servings {
                                Label(servings, systemImage: "person.2")
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)
                            }
                            if let prep = recipe.prepTime {
                                Label("Prep: \(prep)", systemImage: "clock")
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)
                            }
                            if let cook = recipe.cookTime {
                                Label("Cook: \(cook)", systemImage: "flame")
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 16)

                    HStack {
                        Text("\(includedIngredients.count) of \(recipe.ingredients.count) selected")
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Button(includedIngredients.count == recipe.ingredients.count ? "Deselect All" : "Select All") {
                            if includedIngredients.count == recipe.ingredients.count {
                                includedIngredients.removeAll()
                            } else {
                                includedIngredients = Set(0..<recipe.ingredients.count)
                            }
                        }
                        .font(.system(size: 14, weight: .medium))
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
                                    .font(.system(size: 15))
                                    .foregroundStyle(.primary)
                                    .multilineTextAlignment(.leading)

                                Spacer()
                            }
                            .padding(.horizontal, 20)
                            .padding(.vertical, 8)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)

                        if index < recipe.ingredients.count - 1 {
                            Divider().padding(.leading, 52)
                        }
                    }
                }
            }

            // Bottom bar
            VStack(spacing: 0) {
                Divider()
                Button {
                    addIngredientsToList(recipe)
                } label: {
                    Text("Add \(includedIngredients.count) Items to \(list.emoji) \(list.name)")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(
                            includedIngredients.isEmpty ? Color.systemGray3 : accentColor,
                            in: RoundedRectangle(cornerRadius: 12)
                        )
                }
                .disabled(includedIngredients.isEmpty)
                .padding(.horizontal, 20)
                .padding(.top, 14)
                .padding(.bottom, 28)
            }
            .background(.regularMaterial)
        }
    }

    // MARK: Actions

    private func fetchRecipe() {
        let trimmed = urlText.trimmingCharacters(in: .whitespaces)
        let urlStr = trimmed.hasPrefix("http") ? trimmed : "https://\(trimmed)"

        isLoading = true
        errorMessage = nil

        Task {
            do {
                let recipe = try await RecipeImportService.importRecipe(from: urlStr)
                await MainActor.run {
                    parsedRecipe = recipe
                    includedIngredients = Set(0..<recipe.ingredients.count)
                    isLoading = false
                }
            } catch {
                await MainActor.run {
                    errorMessage = error.localizedDescription
                    isLoading = false
                }
            }
        }
    }

    private func addIngredientsToList(_ recipe: ParsedRecipe) {
        let nextOrder = (list.items.map(\.sortOrder).max() ?? -1) + 1

        for (offset, index) in includedIngredients.sorted().enumerated() {
            let ingredient = recipe.ingredients[index]
            let emoji = CustomEmojiService.bestEmoji(for: ingredient, in: modelContext)
            let category = EmojiMatchingService.bestCategory(for: ingredient)

            let item = ListItem(
                name: ingredient,
                emoji: emoji,
                category: category,
                recipeSource: recipe.name,
                sortOrder: nextOrder + offset
            )
            list.addItem(item)
        }

        // Save Recipe model linked to this list (cascade-deleted when the list is deleted)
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
        recipeModel.list = list
        modelContext.insert(recipeModel)

        list.markAsUpdated()

        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif

        dismiss()
    }
}
