//
//  ServicesAisleMemoryService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 27/02/2026.
//

import Foundation
import SwiftData

// MARK: - Aisle Memory Service

/// Learns the user's typical shopping path through a store by analysing
/// category check-off sequences across multiple trips.
struct AisleMemoryService {

    /// Minimum number of recorded trips before a layout is generated.
    static let minimumTripsRequired = 3

    /// Minimum confidence threshold for the learned layout to be used in sorting.
    static let confidenceThreshold = 0.6

    // MARK: - Record a Shopping Path

    /// Saves a path record and rebuilds the learned layout if enough data exists.
    static func recordPath(
        storeName: String,
        categorySequence: [String],
        itemCount: Int,
        in context: ModelContext
    ) {
        let normalized = storeName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty, categorySequence.count >= 2 else { return }

        // Deduplicate consecutive same-category entries
        var deduped: [String] = []
        for cat in categorySequence {
            if deduped.last != cat {
                deduped.append(cat)
            }
        }

        let record = ShoppingPathRecord(
            storeName: normalized,
            categorySequence: deduped,
            itemCount: itemCount
        )
        context.insert(record)

        // Prune to the most recent 20 per store — rebuildLayout only ever reads
        // 20, so older records are dead weight that would otherwise grow (and
        // sync via CloudKit) unbounded over months of trips.
        pruneOldRecords(storeName: normalized, keeping: 20, in: context)

        // Rebuild layout if we have enough trips
        let count = tripCount(for: normalized, in: context)
        if count >= minimumTripsRequired {
            rebuildLayout(storeName: normalized, in: context)
        }
    }

    /// Deletes all but the `keeping` most recent path records for a store.
    private static func pruneOldRecords(storeName: String, keeping: Int, in context: ModelContext) {
        // No `fetchOffset`: SwiftData applies it to saved rows only and still returns
        // pending inserts, which would delete the trip that was just recorded.
        // Pruning on every trip keeps this at most `keeping + 1` records.
        let descriptor = FetchDescriptor<ShoppingPathRecord>(
            predicate: #Predicate<ShoppingPathRecord> { $0.storeName == storeName },
            sortBy: [SortDescriptor(\.recordedAt, order: .reverse)]
        )
        guard let records = try? context.fetch(descriptor) else { return }
        for record in records.dropFirst(keeping) { context.delete(record) }
    }

    // MARK: - Trip Count

    private static func tripCount(for storeName: String, in context: ModelContext) -> Int {
        let descriptor = FetchDescriptor<ShoppingPathRecord>(
            predicate: #Predicate<ShoppingPathRecord> { $0.storeName == storeName }
        )
        return (try? context.fetchCount(descriptor)) ?? 0
    }

    // MARK: - Rebuild Learned Layout

    /// Rebuilds the learned layout for a store using pairwise majority voting.
    static func rebuildLayout(storeName: String, in context: ModelContext) {
        let normalized = storeName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)

        var descriptor = FetchDescriptor<ShoppingPathRecord>(
            predicate: #Predicate<ShoppingPathRecord> { $0.storeName == normalized },
            sortBy: [SortDescriptor(\.recordedAt, order: .reverse)]
        )
        // Use last 20 trips max to keep it recent
        descriptor.fetchLimit = 20

        guard let records = try? context.fetch(descriptor), records.count >= minimumTripsRequired else {
            return
        }

        // Collect all unique categories seen across trips
        let allCategories = Array(Set(records.flatMap(\.categorySequence)))

        // Pairwise counts: how often A appeared before B in a trip
        var pairCount: [String: [String: Int]] = [:]
        for record in records {
            let seq = record.categorySequence
            for i in 0..<seq.count {
                for j in (i + 1)..<seq.count where seq[i] != seq[j] {
                    pairCount[seq[i], default: [:]][seq[j], default: 0] += 1
                }
            }
        }

        // Directed edges A → B where A usually comes before B (ties count at 0.5 strength)
        var edges: [(from: String, to: String, strength: Double)] = []
        for catA in allCategories {
            for catB in allCategories where catA < catB {
                let abCount = pairCount[catA]?[catB] ?? 0
                let baCount = pairCount[catB]?[catA] ?? 0
                let total = abCount + baCount
                guard total > 0 else { continue }

                let abStrength = Double(abCount) / Double(total)
                let baStrength = Double(baCount) / Double(total)
                if abStrength > 0.5 {
                    edges.append((from: catA, to: catB, strength: abStrength))
                } else if baStrength > 0.5 {
                    edges.append((from: catB, to: catA, strength: baStrength))
                } else {
                    edges.append((from: catA, to: catB, strength: 0.5))
                }
            }
        }

        let confidence = edges.isEmpty ? 0.0 : edges.map(\.strength).reduce(0, +) / Double(edges.count)

        // Topological sort, then any default categories not seen in trips appended at the end
        var finalOrder = topologicalSort(nodes: allCategories, edges: edges)
        for cat in AisleCategory.defaultOrder.map(\.rawValue) where !finalOrder.contains(cat) {
            finalOrder.append(cat)
        }

        // Upsert the learned layout
        let existingDescriptor = FetchDescriptor<LearnedStoreLayout>(
            predicate: #Predicate<LearnedStoreLayout> { $0.storeName == normalized }
        )

        if let existing = try? context.fetch(existingDescriptor).first {
            existing.learnedOrder = finalOrder
            existing.confidence = confidence
            existing.tripCount = records.count
            existing.lastUpdatedAt = .now
        } else {
            let layout = LearnedStoreLayout(
                storeName: normalized,
                learnedOrder: finalOrder,
                confidence: confidence,
                tripCount: records.count
            )
            context.insert(layout)
        }
    }

    // MARK: - Topological Sort (Kahn's Algorithm)

    private static func topologicalSort(
        nodes: [String],
        edges: [(from: String, to: String, strength: Double)]
    ) -> [String] {
        var inDegree: [String: Int] = [:]
        var adjacency: [String: [String]] = [:]

        for node in nodes {
            inDegree[node] = 0
            adjacency[node] = []
        }

        for edge in edges {
            adjacency[edge.from, default: []].append(edge.to)
            inDegree[edge.to, default: 0] += 1
        }

        // Ties break by the default aisle order so the result is stable
        let defaultRank = Dictionary(
            AisleCategory.defaultOrder.enumerated().map { ($1.rawValue, $0) },
            uniquingKeysWith: { first, _ in first }
        )
        let byDefaultOrder: (String, String) -> Bool = {
            (defaultRank[$0] ?? Int.max) < (defaultRank[$1] ?? Int.max)
        }

        // Start with nodes that have no incoming edges
        var queue = nodes.filter { (inDegree[$0] ?? 0) == 0 }.sorted(by: byDefaultOrder)
        var result: [String] = []

        while !queue.isEmpty {
            let node = queue.removeFirst()
            result.append(node)

            for neighbor in (adjacency[node] ?? []) {
                inDegree[neighbor, default: 0] -= 1
                if (inDegree[neighbor] ?? 0) == 0 {
                    queue.append(neighbor)
                    queue.sort(by: byDefaultOrder)
                }
            }
        }

        // If there are cycles (shouldn't happen often), append remaining nodes
        let remaining = nodes.filter { !result.contains($0) }
        result.append(contentsOf: remaining.sorted(by: byDefaultOrder))

        return result
    }

    // MARK: - Lookup

    /// Returns the learned layout for a store, if one exists.
    static func learnedLayout(for storeName: String, in context: ModelContext) -> LearnedStoreLayout? {
        let normalized = storeName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        let descriptor = FetchDescriptor<LearnedStoreLayout>(
            predicate: #Predicate<LearnedStoreLayout> { $0.storeName == normalized }
        )
        return try? context.fetch(descriptor).first
    }

    // MARK: - Delete

    /// Deletes the learned layout and all path records for a store.
    static func deleteLayout(storeName: String, in context: ModelContext) {
        let normalized = storeName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)

        let layoutDescriptor = FetchDescriptor<LearnedStoreLayout>(
            predicate: #Predicate<LearnedStoreLayout> { $0.storeName == normalized }
        )
        if let layouts = try? context.fetch(layoutDescriptor) {
            for layout in layouts { context.delete(layout) }
        }

        let recordDescriptor = FetchDescriptor<ShoppingPathRecord>(
            predicate: #Predicate<ShoppingPathRecord> { $0.storeName == normalized }
        )
        if let records = try? context.fetch(recordDescriptor) {
            for record in records { context.delete(record) }
        }
    }
}
