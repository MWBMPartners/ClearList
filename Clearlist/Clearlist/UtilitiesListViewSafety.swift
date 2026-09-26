import Foundation
import SwiftData

/// Check lifecycle metadata before reading properties of a retained model.
/// A saved deletion detaches the instance; its stored properties may no longer load.
@MainActor
enum ListViewSafety {
    static func budgetDisplayRatio(_ ratio: Double) -> Double {
        guard !ratio.isNaN else { return 0 }
        return max(0, min(ratio, 1))
    }

    static func isAvailable<Model: PersistentModel>(_ model: Model, in context: ModelContext) -> Bool {
        model.modelContext === context && !model.isDeleted
    }

    /// Move the IDs the user actually saw, then reconcile with current membership.
    /// A collaborator may remove/check off an item while the drag is in progress.
    static func reorder(_ list: ClearList, category: AisleCategory, renderedIDs: [UUID],
                        from offsets: IndexSet, to destination: Int, in context: ModelContext) {
        guard isAvailable(list, in: context), !list.isSharedViewer,
              !offsets.isEmpty, offsets.allSatisfy({ renderedIDs.indices.contains($0) }),
              (0...renderedIDs.count).contains(destination) else { return }
        let moving = offsets.map { renderedIDs[$0] }
        var reordered = renderedIDs.enumerated().filter { !offsets.contains($0.offset) }.map(\.element)
        let insertion = destination - offsets.filter { $0 < destination }.count
        reordered.insert(contentsOf: moving, at: insertion)
        let current = list.items.filter {
            isAvailable($0, in: context) && !$0.isChecked && $0.category == category
        }.sorted { $0.sortOrder < $1.sortOrder }
        let byID = Dictionary(current.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var seen: Set<UUID> = []
        let order = (reordered + current.map(\.id)).filter { byID[$0] != nil && seen.insert($0).inserted }
        for (index, id) in order.enumerated() { byID[id]?.sortOrder = index }
        list.markAsUpdated()
    }
}
