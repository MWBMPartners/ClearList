import Foundation

enum ExtensionItemMutation {
    /// Shared view-only lists and stale links must not mutate the working copy.
    @discardableResult
    static func apply(_ toggle: ToggleQueueItem, to item: ListItem) -> Bool {
        guard item.id == UUID(uuidString: toggle.itemID),
              let list = item.list, list.id == UUID(uuidString: toggle.listID),
              !list.isSharedViewer else { return false }
        if let source = toggle.sourceID, let sequence = toggle.sourceSequence {
            guard !source.isEmpty, sequence > 0 else { return false }
            var accepted: [String: Int64] = [:]
            if let saved = item.extensionToggleSequencesJSON {
                guard let data = saved.data(using: .utf8),
                      let decoded = try? JSONDecoder().decode([String: Int64].self, from: data) else { return false }
                accepted = decoded
            }
            guard sequence > accepted[source, default: 0] else { return false }
            accepted[source] = sequence
            guard let data = try? JSONEncoder().encode(accepted),
                  let encoded = String(data: data, encoding: .utf8) else { return false }
            item.extensionToggleSequencesJSON = encoded
        }
        // Independent sources (including direct phone edits) retain arrival
        // ordering. A sequence orders one Watch, not clocks across devices.
        // A tick or an untick clears any cross-out, as `toggleChecked` does.
        item.clearCrossOut()
        item.isChecked = toggle.targetChecked
        item.checkedAt = toggle.targetChecked ? toggle.requestedAt : nil
        // Same attribution as an in-app check: collaborators see who ticked it.
        // Only stamp a real display name — never the "Someone" placeholder, which
        // would sync to every collaborator if the profile name hasn't loaded yet.
        item.checkedBy = toggle.targetChecked && list.isSharedRemotely
            ? SharedListSyncEngine.shared.myDisplayNameIfLoaded
            : nil
        list.markAsUpdated()
        return true
    }
}
