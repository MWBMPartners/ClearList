import Foundation

enum ExtensionItemMutation {
    /// Shared view-only lists and stale links must not mutate the working copy.
    ///
    /// A companion tick obeys the List Rules like an in-app tick (docs/widgets/DESIGN.md W11, iOS bug 1.54): a snapshot
    /// can be older than a rules change, and an old widget or the Watch may send a tick that is now refused or held.
    /// On a shared list, a `refused` tick leaves the item as it is (the caller still acknowledges the operation), a
    /// `pending` tick asks for approval (`ListItem.askTick`), and an `allowed` one ticks. `actor`, `me` and `name` are
    /// the account's standing, id and display name; they default to the sync engine's, and tests pass their own.
    @MainActor @discardableResult
    static func apply(_ toggle: ToggleQueueItem, to item: ListItem, actor: ItemActor? = nil, me: String? = nil,
                      name: String? = nil) -> Bool {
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
        if list.isSharedRemotely {
            let who = actor ?? SharedListSyncEngine.shared.itemActor(for: list)
            let facts = item.ruleFacts
            if toggle.targetChecked, !item.isChecked {
                switch ItemRules.tick(who, list.rules, facts) {
                case .refused:
                    return false
                case .pending:
                    // Already waiting: another tap changes nothing.
                    guard !item.isTickPending, let user = me ?? SharedListSyncEngine.shared.myUserIDForRules else { return false }
                    item.clearCrossOut()
                    item.askTick(userID: user, name: name ?? SharedListSyncEngine.shared.myDisplayNameIfLoaded,
                                 now: toggle.requestedAt)
                    list.markAsUpdated()
                    return true
                case .allowed:
                    break
                }
            } else if !toggle.targetChecked, item.isChecked, !ItemRules.canUntick(who, list.rules, facts) {
                return false
            }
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
