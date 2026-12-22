//
//  UtilitiesListTypeWords.swift
//  Clearlist
//
//  How people speak of what goes in each built-in kind of list, for `ListPurpose.profile(kindWords:)`. A kind helps a list
//  along and never decides where something goes. Android: `ListTypeWords.kt`; the same answers on
//  ClearlistTests/ListPurposeVectors.json.
//

import Foundation

extension ListType {
    /// Everyday words in the app's language.
    nonisolated var everydayWords: String {
        switch self {
        case .grocery: "grocery food drink shopping supermarket household pantry"
        case .todo: "task job chore errand reminder"
        case .packing: "packing luggage suitcase travel holiday"
        case .gift: "gift present birthday"
        case .general: ""
        }
    }
}
