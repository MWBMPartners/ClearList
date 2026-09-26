import Foundation

enum ExtensionItemMutation {
    /// Shared view-only lists and stale links must not mutate the working copy.
    @discardableResult
    static func apply(_ toggle: ToggleQueueItem, to item: ListItem) -> Bool {
        guard item.id == UUID(uuidString: toggle.itemID),
              let list = item.list, list.id == UUID(uuidString: toggle.listID),
              !list.isSharedViewer else { return false }
        item.isChecked = toggle.targetChecked
        item.checkedAt = toggle.targetChecked ? toggle.requestedAt : nil
        item.checkedBy = nil
        list.markAsUpdated()
        return true
    }
}
