//
//  ModelsRecipe.swift
//  Clearlist
//
//  Persisted recipe model — stores imported recipe metadata and ingredients.
//  Future-proofed for recipe sharing app sync.
//

import Foundation
import SwiftData

@Model
final class Recipe {
    var id: UUID = UUID()
    var name: String = ""
    var sourceURL: String?
    var imageURL: String?
    var servings: String?
    var prepTime: String?
    var cookTime: String?
    /// JSON-encoded array of ingredient strings.
    var ingredientsJSON: String = "[]"
    /// JSON-encoded array of instruction strings.
    var instructionsJSON: String = "[]"
    var createdAt: Date = Date()
    var updatedAt: Date = Date()

    /// The list this recipe was imported into. Nil for standalone/archived recipes.
    var list: ClearList?

    /// Transient caches — not persisted, decoded lazily on first access.
    @Transient private var _ingredientsCache: [String]?
    @Transient private var _instructionsCache: [String]?

    init(
        name: String,
        sourceURL: String? = nil,
        imageURL: String? = nil,
        servings: String? = nil,
        prepTime: String? = nil,
        cookTime: String? = nil,
        ingredients: [String] = [],
        instructions: [String] = []
    ) {
        self.id = UUID()
        self.name = name
        self.sourceURL = sourceURL
        self.imageURL = imageURL
        self.servings = servings
        self.prepTime = prepTime
        self.cookTime = cookTime
        self.ingredientsJSON = Self.encode(ingredients)
        self.instructionsJSON = Self.encode(instructions)
        self._ingredientsCache = ingredients
        self._instructionsCache = instructions
        self.createdAt = .now
        self.updatedAt = .now
    }

    var ingredients: [String] {
        get {
            if let cached = _ingredientsCache { return cached }
            let decoded = Self.decode(ingredientsJSON)
            _ingredientsCache = decoded
            return decoded
        }
        set {
            ingredientsJSON = Self.encode(newValue)
            _ingredientsCache = newValue
        }
    }

    var instructions: [String] {
        get {
            if let cached = _instructionsCache { return cached }
            let decoded = Self.decode(instructionsJSON)
            _instructionsCache = decoded
            return decoded
        }
        set {
            instructionsJSON = Self.encode(newValue)
            _instructionsCache = newValue
        }
    }

    // MARK: - Private Helpers

    private static func encode(_ array: [String]) -> String {
        (try? JSONEncoder().encode(array))
            .flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
    }

    private static func decode(_ json: String) -> [String] {
        guard let data = json.data(using: .utf8) else { return [] }
        return (try? JSONDecoder().decode([String].self, from: data)) ?? []
    }
}
