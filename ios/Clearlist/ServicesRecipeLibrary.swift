//
//  ServicesRecipeLibrary.swift
//  Clearlist
//
//  ClearList V2's recipe library: every `Recipe` on the device (docs/clearlist-v2/ARCHITECTURE.md A6). V1 ties an
//  imported recipe to its list, and `ClearList.recipes` deletes it with the list. That rule stays, for V1 and for other
//  devices still on it. In V2 no recipe is on a list, so no list takes one with it.
//

import Foundation
import SwiftData

@MainActor
enum RecipeLibrary {
    /// Takes every recipe off its list, keeping the recipe and the list. For V2 only: at launch, on coming to the
    /// foreground (iCloud can bring one another device imported) and before a list is deleted. Returns how many moved. One on
    /// a list this account can't see stays there: away from it, nothing would say whose it is.
    @discardableResult
    static func adopt(in context: ModelContext) -> Int {
        let onAList = FetchDescriptor<Recipe>(predicate: #Predicate { $0.list != nil })
        guard let recipes = try? context.fetch(onAList).filter(\.isVisibleToCurrentAccount), !recipes.isEmpty else { return 0 }
        for recipe in recipes { recipe.list = nil }
        try? context.save()
        return recipes.count
    }
}

// MARK: - A recipe as V2 reads and writes it

extension Recipe {
    /// The structured recipe: the stored one, else what V1's fields say. Nil when those are too big to hold.
    var document: RecipeDocument? {
        documentJSON.flatMap(RecipeDocument.decode) ?? RecipeDocument.from(plain)
    }

    private var plain: RecipeDocument.Plain {
        func strings(_ json: String) -> [String] { (try? JSONDecoder().decode([String].self, from: Data(json.utf8))) ?? [] }
        return RecipeDocument.Plain(title: name, sourceURL: sourceURL, imageURL: imageURL, servings: servings, prepTime: prepTime,
                                    cookTime: cookTime, ingredients: strings(ingredientsJSON), instructions: strings(instructionsJSON))
    }

    var tags: [String] {
        get { tagsJSON.flatMap { try? JSONDecoder().decode([String].self, from: Data($0.utf8)) } ?? [] }
        set {
            let text = newValue.isEmpty ? nil : (try? JSONEncoder().encode(newValue)).map { String(decoding: $0, as: UTF8.self) }
            if tagsJSON != text { tagsJSON = text }
        }
    }

    var ingredientLines: [String] { document?.ingredients.map(\.text) ?? [] }

    /// Saves the document, and V1's fields beside it for anything that still reads them. False, with nothing changed,
    /// when it is out of bounds.
    @discardableResult
    func apply(_ document: RecipeDocument) -> Bool {
        guard let text = document.encoded() else { return false }
        func json(_ lines: [String]) -> String {
            (try? JSONEncoder().encode(lines)).map { String(decoding: $0, as: UTF8.self) } ?? "[]"
        }
        let plain = document.plain
        documentJSON = text
        name = plain.title
        sourceURL = plain.sourceURL
        imageURL = plain.imageURL
        servings = plain.servings
        prepTime = plain.prepTime
        cookTime = plain.cookTime
        ingredientsJSON = json(plain.ingredients)
        instructionsJSON = json(plain.instructions)
        updatedAt = Date()
        return true
    }

    @MainActor
    static func find(_ id: UUID, in context: ModelContext) -> Recipe? {
        (try? context.fetch(FetchDescriptor<Recipe>(predicate: #Predicate { $0.id == id })))?.first
    }
}

extension RecipeLibrary {
    /// A new recipe in the library. Nil when it is out of bounds. The caller saves.
    @discardableResult
    static func add(_ document: RecipeDocument, in context: ModelContext) -> Recipe? {
        let recipe = Recipe(name: document.title)
        guard recipe.apply(document) else { return nil }
        context.insert(recipe)
        return recipe
    }
}

// MARK: - Importing by link

extension RecipeImportService {
    /// V1's import (the same fetch, guards and errors), read into the structured recipe: sections, author and stated
    /// diets too. What the richer reader can't take falls back to V1's reading.
    static func importDocument(from urlString: String) async throws -> RecipeDocument {
        let html = try await fetchHTML(from: urlString)
        let blocks = extractJSONLD(from: html)
        if let document = RecipeReading.document(jsonLD: blocks, url: urlString) { return document }
        for block in blocks {
            guard let parsed = parseRecipeFromJSONLD(block, sourceURL: urlString) else { continue }
            let plain = RecipeDocument.Plain(title: parsed.name, sourceURL: parsed.sourceURL, imageURL: parsed.imageURL,
                                             servings: parsed.servings, prepTime: parsed.prepTime, cookTime: parsed.cookTime,
                                             ingredients: parsed.ingredients, instructions: parsed.instructions)
            guard let document = RecipeDocument.from(plain) else { break }
            return document
        }
        throw RecipeImportError.noRecipeFound
    }
}
