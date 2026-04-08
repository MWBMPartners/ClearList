//
//  ServicesAisleMemoryService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 27/02/2026.
//

import Foundation
import Combine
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

        // Rebuild layout if we have enough trips
        let count = tripCount(for: normalized, in: context)
        if count >= minimumTripsRequired {
            rebuildLayout(storeName: normalized, in: context)
        }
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

        // Build pairwise frequency matrix: how often A appears before B
        var pairCount: [String: [String: Int]] = [:]
        var pairTotal: [String: [String: Int]] = [:]

        for catA in allCategories {
            pairCount[catA] = [:]
            pairTotal[catA] = [:]
            for catB in allCategories where catA != catB {
                pairCount[catA]?[catB] = 0
                pairTotal[catA]?[catB] = 0
            }
        }

        for record in records {
            let seq = record.categorySequence
            for i in 0..<seq.count {
                for j in (i + 1)..<seq.count {
                    let a = seq[i]
                    let b = seq[j]
                    guard a != b else { continue }
                    // A appeared before B in this trip
                    pairCount[a]?[b, default: 0] += 1
                    pairTotal[a]?[b, default: 0] += 1
                    pairTotal[b]?[a, default: 0] += 1
                }
            }
        }

        // Build directed edges where A → B if A usually comes before B
        var edges: [(from: String, to: String, strength: Double)] = []
        var totalStrength = 0.0
        var edgeCount = 0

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
                    totalStrength += abStrength
                } else if baStrength > 0.5 {
                    edges.append((from: catB, to: catA, strength: baStrength))
                    totalStrength += baStrength
                } else {
                    // Tied — still count but with 0.5 strength
                    edges.append((from: catA, to: catB, strength: 0.5))
                    totalStrength += 0.5
                }
                edgeCount += 1
            }
        }

        let confidence = edgeCount > 0 ? totalStrength / Double(edgeCount) : 0.0

        // Topological sort using Kahn's algorithm
        let sorted = topologicalSort(nodes: allCategories, edges: edges)

        // Include any default categories not seen in trips, appended at end
        let defaultOrder = AisleCategory.defaultOrder.map(\.rawValue)
        var finalOrder = sorted
        for cat in defaultOrder where !finalOrder.contains(cat) {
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

        // Start with nodes that have no incoming edges
        var queue = nodes.filter { (inDegree[$0] ?? 0) == 0 }
        // Sort queue by default order for stability
        let defaultOrder = AisleCategory.defaultOrder.map(\.rawValue)
        queue.sort { (defaultOrder.firstIndex(of: $0) ?? Int.max) < (defaultOrder.firstIndex(of: $1) ?? Int.max) }

        var result: [String] = []

        while !queue.isEmpty {
            let node = queue.removeFirst()
            result.append(node)

            for neighbor in (adjacency[node] ?? []) {
                inDegree[neighbor, default: 0] -= 1
                if (inDegree[neighbor] ?? 0) == 0 {
                    queue.append(neighbor)
                    // Re-sort to maintain stability
                    queue.sort { (defaultOrder.firstIndex(of: $0) ?? Int.max) < (defaultOrder.firstIndex(of: $1) ?? Int.max) }
                }
            }
        }

        // If there are cycles (shouldn't happen often), append remaining nodes
        let remaining = nodes.filter { !result.contains($0) }
        result.append(contentsOf: remaining.sorted {
            (defaultOrder.firstIndex(of: $0) ?? Int.max) < (defaultOrder.firstIndex(of: $1) ?? Int.max)
        })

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

    /// Returns all learned layouts, sorted by most recently updated.
    static func allLearnedLayouts(in context: ModelContext) -> [LearnedStoreLayout] {
        let descriptor = FetchDescriptor<LearnedStoreLayout>(
            sortBy: [SortDescriptor(\.lastUpdatedAt, order: .reverse)]
        )
        return (try? context.fetch(descriptor)) ?? []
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

    // MARK: - Convert to Manual

    /// Creates a manual StoreLayout from a learned layout.
    @discardableResult
    static func convertToManual(_ layout: LearnedStoreLayout, in context: ModelContext) -> StoreLayout {
        let order = layout.aisleOrder
        let storeLayout = StoreLayout(
            storeName: layout.storeName.capitalized,
            aisleOrder: order.isEmpty ? AisleCategory.defaultOrder : order
        )
        context.insert(storeLayout)
        return storeLayout
    }
}
