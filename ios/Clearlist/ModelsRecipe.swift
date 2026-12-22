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
    /// ClearList V2: the structured recipe (`RecipeDocument.encoded()`), beside the fields above, which V1 goes on
    /// reading. Nil until V2 reads or saves the recipe. Optional with a nil default, so older builds keep decoding.
    /// CloudKit: deploy `CD_documentJSON` and `CD_sharedRevision` on `CD_Recipe` to Production before V2 is on.
    var documentJSON: String? = nil
    /// The revision of the author's copy on the server this device last saw (`clearlist_save_recipe`,
    /// API_CONTRACT §16.3). Nil: never put on a shared project.
    var sharedRevision: Int? = nil
    /// ClearList V2's library, on the person's own devices and iCloud only, never sent to a plan's members: a favourite,
    /// their tags (cuisine, category, anything) as a JSON array, and their notes. CloudKit: as above, with
    /// `CD_isFavourite`, `CD_tagsJSON` and `CD_notes`.
    var isFavourite: Bool = false
    var tagsJSON: String? = nil
    var notes: String? = nil

    /// The list this recipe was imported into. Nil for standalone/archived recipes, and for every recipe in V2's
    /// library (`RecipeLibrary.adopt`): a list takes its recipes with it when it is deleted.
    var list: ClearList?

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
        self.createdAt = .now
        self.updatedAt = .now
    }

    // MARK: - Private Helpers

    private static func encode(_ array: [String]) -> String {
        (try? JSONEncoder().encode(array))
            .flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
    }
}

extension Recipe {
    /// Whether this account may see it: a recipe still on another account's shared list may not be (ClearList V2 lists
    /// recipes away from their lists).
    @MainActor var isVisibleToCurrentAccount: Bool { !isDeleted && (list?.isVisibleToCurrentAccount ?? true) }
}
