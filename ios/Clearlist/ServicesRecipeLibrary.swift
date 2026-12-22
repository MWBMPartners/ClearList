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
    /// foreground (iCloud can bring one another device imported) and before a list is deleted. Returns how many moved.
    @discardableResult
    static func adopt(in context: ModelContext) -> Int {
        let onAList = FetchDescriptor<Recipe>(predicate: #Predicate { $0.list != nil })
        guard let recipes = try? context.fetch(onAList), !recipes.isEmpty else { return 0 }
        for recipe in recipes { recipe.list = nil }
        try? context.save()
        return recipes.count
    }
}
