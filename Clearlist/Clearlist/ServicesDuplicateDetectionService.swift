//
//  ServicesDuplicateDetectionService.swift
//  Clearlist
//
//  Detects potential duplicate items when adding to a list.
//  Uses normalized names to catch cases like "Milk" vs "Semi Skimmed Milk"
//  or "Chicken Breast" vs "Chicken".
//

import Foundation
import Combine

// MARK: - Duplicate Match

struct DuplicateMatch: Identifiable {
    let id = UUID()
    let existingItem: String
    let existingEmoji: String
    let matchType: MatchType
    let similarity: Double

    enum MatchType: String {
        case exact      = "Already on list"
        case substring  = "Similar item on list"
        case normalized = "May be the same item"
    }
}

// MARK: - Duplicate Detection Service

struct DuplicateDetectionService {

    /// Checks if `newName` might be a duplicate of any item already on the list.
    /// Returns the best match, or nil if no likely duplicate found.
    static func findDuplicate(
        newName: String,
        existingItems: [(name: String, emoji: String)]
    ) -> DuplicateMatch? {
        let newLower = newName.lowercased().trimmingCharacters(in: .whitespaces)
        let newNormalized = normalizeName(newName)

        guard !newLower.isEmpty else { return nil }

        var bestMatch: DuplicateMatch?
        var bestSimilarity: Double = 0

        for existing in existingItems {
            let existingLower = existing.name.lowercased().trimmingCharacters(in: .whitespaces)
            let existingNormalized = normalizeName(existing.name)

            // Exact match
            if newLower == existingLower {
                return DuplicateMatch(
                    existingItem: existing.name,
                    existingEmoji: existing.emoji,
                    matchType: .exact,
                    similarity: 1.0
                )
            }

            // Normalized name exact match (e.g. "Tesco Semi Skimmed Milk 2pt" and "Semi Skimmed Milk")
            if !newNormalized.isEmpty && !existingNormalized.isEmpty && newNormalized == existingNormalized {
                let match = DuplicateMatch(
                    existingItem: existing.name,
                    existingEmoji: existing.emoji,
                    matchType: .normalized,
                    similarity: 0.9
                )
                if 0.9 > bestSimilarity {
                    bestMatch = match
                    bestSimilarity = 0.9
                }
                continue
            }

            // Substring containment (one contains the other)
            if newLower.count >= 3 && existingLower.count >= 3 {
                if existingLower.contains(newLower) || newLower.contains(existingLower) {
                    let shorter = min(newLower.count, existingLower.count)
                    let longer = max(newLower.count, existingLower.count)
                    let sim = Double(shorter) / Double(longer)

                    // Only flag if the shorter string is a meaningful portion of the longer
                    if sim >= 0.4 && sim > bestSimilarity {
                        bestMatch = DuplicateMatch(
                            existingItem: existing.name,
                            existingEmoji: existing.emoji,
                            matchType: .substring,
                            similarity: sim
                        )
                        bestSimilarity = sim
                    }
                }
            }

            // Word overlap check for multi-word items
            let newWords = Set(newLower.split(separator: " ").map(String.init))
            let existingWords = Set(existingLower.split(separator: " ").map(String.init))

            if newWords.count >= 2 && existingWords.count >= 2 {
                let common = newWords.intersection(existingWords)
                let union = newWords.union(existingWords)
                let jaccard = Double(common.count) / Double(union.count)

                // Filter out common grocery words that don't indicate similarity
                let stopWords: Set<String> = ["the", "a", "of", "and", "with", "in", "for", "free", "range", "organic"]
                let meaningfulCommon = common.subtracting(stopWords)

                if jaccard >= 0.5 && meaningfulCommon.count >= 1 && jaccard > bestSimilarity {
                    bestMatch = DuplicateMatch(
                        existingItem: existing.name,
                        existingEmoji: existing.emoji,
                        matchType: .substring,
                        similarity: jaccard
                    )
                    bestSimilarity = jaccard
                }
            }
        }

        return bestMatch
    }

    /// Lightweight name normalizer — strips weights, sizes, and common noise.
    /// Mirrors ReceiptScannerService.publicNormalizeName but doesn't depend on UIKit.
    private static func normalizeName(_ name: String) -> String {
        var normalized = name.lowercased()
            .trimmingCharacters(in: .whitespacesAndNewlines)

        // Strip weight/size indicators
        normalized = normalized.replacingOccurrences(
            of: #"\b\d+\.?\d*\s*(pt|pint|ml|l|litre|liter|g|kg|oz|lb|pack)\b"#,
            with: "",
            options: .regularExpression
        )

        // Collapse whitespace
        normalized = normalized.replacingOccurrences(
            of: #"\s{2,}"#,
            with: " ",
            options: .regularExpression
        ).trimmingCharacters(in: .whitespacesAndNewlines)

        return normalized
    }
}
