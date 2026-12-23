//
//  UtilitiesWordMeaning.swift
//
//  How near in meaning a list's words are to a capture's, by Apple's word vectors on the device: a gecko's shed log finds the list called
//  "Reptiles" though no word is shared. The last step of choosing a list (`CaptureContext.alike`): only asked when nothing else finds one,
//  and only ever offered. Nothing is downloaded or sent. There are vectors for English only; words of another language mostly have none,
//  and then it says nothing. Measured in supabase/eval/thousand/MENU.md, arm B.
//

import Foundation
import NaturalLanguage

nonisolated enum WordMeaning {
    static let maxItems = 12, maxConcepts = 8, maxLists = 200

    /// One list as far as this goes: its name, what the person said it is for, and what is on it, the newest first.
    struct Words { var id: String, name: String, purpose: String?, items: [String] }

    static func alike(_ meaning: CaptureMeaning, _ lists: [Words]) -> [ListAlike] {
        guard let model = NLEmbedding.wordEmbedding(for: .english) else { return [] }
        return alike(meaning, lists) { model.vector(for: $0) }
    }

    /// The same with any model, for the tests.
    static func alike(_ meaning: CaptureMeaning, _ lists: [Words], vector: (String) -> [Double]?) -> [ListAlike] {
        var known: [String: [Double]?] = [:]
        /// The mean of a phrase's words, one long.
        func phrase(_ text: String) -> [Double]? {
            if let had = known[text] { return had }
            let found = centre(text.lowercased().split { !$0.isLetter && !$0.isNumber }.compactMap { vector(String($0)) })
            known[text] = .some(found)
            return found
        }
        let said = (meaning.belongs ?? []) + [meaning.type].compactMap { $0 } + meaning.concepts.prefix(maxConcepts) + [meaning.title].compactMap { $0 }
        guard let own = centre(said.compactMap(phrase)) else { return [] }
        return lists.prefix(maxLists).compactMap { list in
            centre(([list.name] + [list.purpose].compactMap { $0 } + list.items.prefix(maxItems)).compactMap(phrase))
                .map { ListAlike(id: list.id, score: zip($0, own).reduce(0) { $0 + $1.0 * $1.1 }) }
        }
    }

    private static func centre(_ vectors: [[Double]]) -> [Double]? {
        guard var sum = vectors.first else { return nil }
        for vector in vectors.dropFirst() { for index in sum.indices { sum[index] += vector[index] } }
        let length = sum.reduce(0) { $0 + $1 * $1 }.squareRoot()
        return length > 0 ? sum.map { $0 / length } : nil
    }
}
